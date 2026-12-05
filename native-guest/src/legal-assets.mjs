import { createHash } from 'node:crypto'
import { readFile, readdir, mkdir, writeFile } from 'node:fs/promises'
import path from 'node:path'
import Bundle from 'bare-bundle'

const digest = (bytes) => createHash('sha256').update(bytes).digest('hex')
const legalFile = /^(?:licen[cs]e|copying|notice)(?:[._-].*)?$/i

/** Bundle file roots, not every installed dependency. Nested package copies
 * retain their own lock identity rather than borrowing a parent's version. */
export function bundlePackages(bundle) {
  const roots = new Set()
  for (const key of bundle.keys()) {
    const last = key.lastIndexOf('/node_modules/')
    if (last < 0) continue
    const tail = key.slice(last + 14).split('/')
    const root = key.slice(1, last + 14) + tail.slice(0, tail[0].startsWith('@') ? 2 : 1).join('/')
    if (root.split('/').some((part) => !part || part === '.' || part === '..'))
      throw new Error('Unsafe bundled package path')
    roots.add(root)
  }
  return [...roots].sort()
}

async function checkedFile(file, expected) {
  const bytes = await readFile(file)
  if (digest(bytes) !== expected) throw new Error('Pinned upstream notice differs')
  return bytes
}

function coreModificationNotice(pin) {
  return `QV.AC Core ${pin.coreVersion}\nQBoard source compatibility patch: ${pin.compatibilityPatch}\n\n` +
    'QBoard adds an explicit in-process guest entry and disables the guest blob HTTP listener.\n' +
    'It disables local video decoding and PDF rasterization in the text-only guest.\n' +
    'Phone image normalization and preview encoding explicitly reject unsupported media.\n' +
    'Original upstream license and NOTICE remain unchanged in adjacent assets.\n\n' +
    'Reviewed source hashes and patch inputs: gradle/native-guest.json.\n' +
    'Patch implementation: native-guest/prepare.mjs and native-guest/src.\n' +
    'For an explicitly linked account device, QBoard checks the selected project, agent and runner before writing a chat.\n' +
    'QBoard maintains this Android compatibility adapter.\n'
}

/** Preserve bytes and independent evidence, without treating a missing filename
 * as failed source verification or a package declaration as legal clearance. */
export async function writeGuestAttributions({ bundleFile, stage, lockFile, assets, pin,
  evidence = [], canonicalLicenses = [], derivedAttributions = [] }) {
  const bundleBytes = await readFile(bundleFile)
  const bundle = Bundle.from(bundleBytes)
  const lock = JSON.parse(await readFile(lockFile, 'utf8'))
  const core = path.join(stage, 'node_modules/@qvac/core')
  const license = await checkedFile(path.join(core, 'LICENSE.md'), pin.coreLicenseSha256)
  const notice = await checkedFile(path.join(core, 'NOTICE.md'), pin.coreNoticeSha256)
  const modifications = Buffer.from(coreModificationNotice(pin))
  const packages = []
  const texts = []
  let offset = 0
  const append = (label, bytes) => {
    const heading = Buffer.from(`\n===== ${label} =====\n`)
    const range = { offset: offset + heading.length, length: bytes.length }
    texts.push(heading, bytes, Buffer.from('\n'))
    offset += heading.length + bytes.length + 1
    return range
  }
  // Only these canonical terms are shared. Actual upstream documents remain
  // byte-for-byte, including appendices containing their own copyright notices.
  const canonical = new Map()
  const derived = new Map()
  for (const root of bundlePackages(bundle)) {
    const installed = path.join(stage, root)
    const pkg = JSON.parse(await readFile(path.join(installed, 'package.json'), 'utf8'))
    const entry = lock.packages[root]
    if (!entry || entry.version !== pkg.version || !entry.integrity)
      throw new Error(`Bundled package is not pinned by the npm lock: ${root}`)
    const matches = evidence.filter((row) => row.package === pkg.name && row.version === pkg.version)
    if (matches.length > 1) throw new Error('Duplicate package attribution evidence')
    const reviewed = matches[0]
    if (reviewed && (reviewed.licenseDeclared !== pkg.license ||
      reviewed.sourceEvidence?.npmIntegrity !== entry.integrity))
      throw new Error(`Attribution evidence differs from the pinned package: ${root}`)
    const upstreamNotices = []
    for (const file of (await readdir(installed, { withFileTypes: true })).filter((f) => f.isFile() && legalFile.test(f.name)).sort((a, b) => a.name < b.name ? -1 : a.name > b.name ? 1 : 0)) {
      const bytes = await readFile(path.join(installed, file.name))
      upstreamNotices.push({ file: file.name, sha256: digest(bytes), origin: 'npm-tarball',
        noticeRange: append(`${pkg.name} ${pkg.version} / ${file.name}`, bytes) })
    }
    const source = reviewed?.sourceEvidence
    if (source?.manifestAuthor) {
      if (pkg.author !== source.manifestAuthor || reviewed.canonicalLicense !== pkg.license)
        throw new Error('Reviewed author or license differs from the package manifest')
      const url = `${source.repository}/tree/${source.verifiedSourceCommit}`
      append(`${pkg.name} ${pkg.version} / ${pkg.license}`, Buffer.from(
        `The upstream package lists ${pkg.author} as its author.\n${url}\n` +
        `See the “Canonical ${pkg.license} license terms” section.\n`))
    }
    const canonicalLicenseRefs = []
    if (reviewed?.canonicalLicense) {
      const items = canonicalLicenses.filter((row) => row.license === reviewed.canonicalLicense)
      if (items.length !== 1) throw new Error('Missing or duplicate canonical license')
      const item = items[0]
      if (!canonical.has(item.sha256)) {
        const bytes = await checkedFile(item.file, item.sha256)
        canonical.set(item.sha256, { license: item.license, sha256: item.sha256, url: item.url,
          noticeRange: append(`Canonical ${item.license} license terms`, bytes) })
      }
      canonicalLicenseRefs.push(item.sha256)
    }
    const packageDerived = []
    for (const id of reviewed?.derivedAttributions ?? []) {
      const items = derivedAttributions.filter((row) => row.id === id && row.package === pkg.name && row.version === pkg.version)
      if (items.length !== 1) throw new Error('Missing or duplicate derived attribution')
      const item = items[0]
      if (item.reconstructedBytesMatch !== true ||
        digest(await readFile(path.join(installed, item.reconstructedFile))) !== item.reconstructedSha256)
        throw new Error('Derived attribution does not match the shipped generated data')
      if (!derived.has(id)) {
        const bytes = await checkedFile(item.file, item.sha256)
        const { file, ...record } = item
        derived.set(id, { ...record, noticeRange: append(`${id} / derived MIME data for ${pkg.name} (not package authorship)`, bytes) })
      }
      packageDerived.push(id)
    }
    const reviewDisposition = reviewed?.reviewDisposition ?? {
      status: upstreamNotices.length ? 'upstream-documents-preserved' : 'awaiting-attribution-review',
      reason: upstreamNotices.length ? 'Original documents are preserved; source and legal approval are separate qualifications.' :
        'No root legal document was discovered; source and notice requirements need review, without presuming a violation.',
      legalApproval: false }
    if (reviewDisposition.status === 'awaiting-copyright-review' && reviewDisposition.reason)
      append(`${pkg.name} ${pkg.version} / ${pkg.license}`, Buffer.from(reviewDisposition.reason + '\n'))
    packages.push({ package: pkg.name, version: pkg.version, lockPath: root, integrity: entry.integrity,
      sourceVerified: reviewed?.sourceVerified === true, sourceEvidence: reviewed?.sourceEvidence ?? null,
      licenseDeclared: pkg.license ?? null, upstreamNotices, canonicalLicenseRefs,
      derivedAttributions: packageDerived, reviewDisposition,
      qboardModification: pkg.name === pin.corePackage ? pin.compatibilityPatch : null })
  }
  const pending = packages.filter((row) => row.reviewDisposition.status.startsWith('awaiting-')).map((row) => row.lockPath)
  const payload = Buffer.concat(texts)
  const inventory = { schemaVersion: 2, bundleSha256: digest(bundleBytes),
    linkedNativeAddons: [...bundle.addons].sort(), packages,
    canonicalLicenses: [...canonical.values()], derivedAttributions: [...derived.values()],
    attributionReviewPending: pending,
    assetSha256: { 'qvac-core-LICENSE.txt': digest(license), 'qvac-core-NOTICE.txt': digest(notice),
      'qvac-core-MODIFICATIONS.txt': digest(modifications), 'qvac-guest-NOTICES.txt': digest(payload) } }
  const directory = path.join(assets, 'licenses')
  await mkdir(directory, { recursive: true })
  await writeFile(path.join(directory, 'qvac-core-LICENSE.txt'), license)
  await writeFile(path.join(directory, 'qvac-core-NOTICE.txt'), notice)
  await writeFile(path.join(directory, 'qvac-core-MODIFICATIONS.txt'), modifications)
  await writeFile(path.join(directory, 'qvac-guest-NOTICES.txt'), payload)
  await writeFile(path.join(directory, 'qvac-guest-inventory.json'), JSON.stringify(inventory, null, 2) + '\n')
  if (pending.length) console.warn(`Guest attribution review pending: ${pending.join(', ')}`)
  return inventory
}
