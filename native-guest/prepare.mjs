import { cp, mkdir, mkdtemp, readFile, readdir, rename, rm, symlink, writeFile } from 'node:fs/promises'
import { execFileSync } from 'node:child_process'
import path from 'node:path'
import os from 'node:os'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { addonSoname, equivalentElfLoads } from './src/android-elf.mjs'
import { patchMobileCore, patchRunnerSelection, narrowGuestImport, requireGuestModule } from './src/core-mobile-patch.mjs'

const source = path.dirname(fileURLToPath(import.meta.url))
const root = path.dirname(source)
const pin = JSON.parse(await readFile(path.join(root, 'gradle/native-guest.json'), 'utf8'))
const provenance = JSON.parse(await readFile(path.join(source, 'licenses/provenance.json'), 'utf8'))
const abi = pin.androidAbi
if (abi !== 'arm64-v8a') throw new Error('Unqualified Android guest ABI')

/** Patch a private build copy of the published package. This is an additive
 * public export, not a consumer importing an unexported path or stubbing Bare. */
async function patchCore(copy) {
  const pkg = path.join(copy, 'package.json')
  const core = path.join(copy, 'dist-lib/lib/core.js')
  const patched = patchMobileCore(JSON.parse(await readFile(pkg, 'utf8')), await readFile(core, 'utf8'), pin)
  await writeFile(core, patched.source)
  const send = path.join(copy, 'dist-lib/lib/core/send.js')
  await writeFile(send, patchRunnerSelection(await readFile(send, 'utf8'), pin))
  await cp(path.join(source, 'src/mobile-guest.mjs'), path.join(copy, 'dist-lib/mobile-guest.js'))
  await cp(path.join(source, 'src/workspace-discovery.mjs'), path.join(copy, 'dist-lib/workspace-discovery.mjs'))
  await writeFile(pkg, JSON.stringify(patched.manifest, null, 2) + '\n')
  for (const change of pin.narrowedImports) {
    const target = path.join(copy, change.path)
    await writeFile(target, narrowGuestImport(await readFile(target, 'utf8'), change))
  }
  const media = path.join(copy, 'dist-lib/lib/qboard-guest-media')
  await cp(path.join(source, 'src/guest-media'), media, { recursive: true })
  for (const change of pin.unsupportedGuestModules) {
    const target = path.join(copy, change.path)
    requireGuestModule(await readFile(target, 'utf8'), change)
    const modulePath = path.relative(path.dirname(target), path.join(media, change.adapter)).split(path.sep).join('/')
    await writeFile(target, `// Modified by QBoard: ${pin.compatibilityPatch}; phone media is explicitly unsupported.\n` +
      `export * from '${modulePath.startsWith('.') ? modulePath : './' + modulePath}'\n`)
  }
}

async function installLockedPackages(directory, offline) {
  const installation = path.join(directory, 'locked-install')
  await mkdir(installation)
  for (const name of ['package.json', 'package-lock.json']) {
    await cp(path.join(source, name), path.join(installation, name))
  }
  const args = ['ci', '--ignore-scripts', '--no-audit', '--no-fund', '--include=dev', '--include=optional']
  if (offline) args.push('--offline')
  execFileSync('npm', args, { cwd: installation, stdio: 'inherit' })
  return path.join(installation, 'node_modules')
}

async function stage(directory, own) {
  const modules = path.join(directory, 'node_modules')
  const qvac = path.join(modules, '@qvac')
  await mkdir(qvac, { recursive: true })
  // The Bare target shares native modules with this guest. Refuse a different
  // package version or tarball when building the standalone workspace sources.
  const workspaceLock = JSON.parse(await readFile(path.join(root, 'workspace-agent/package-lock.json')))
  const guestLock = JSON.parse(await readFile(path.join(source, 'package-lock.json')))
  const workspaceManifest = JSON.parse(await readFile(path.join(root, 'workspace-agent/package.json')))
  for (const [name, version] of Object.entries(workspaceManifest.peerDependencies)) {
    const key = 'node_modules/' + name
    const locked = workspaceLock.packages[key]
    const installed = JSON.parse(await readFile(path.join(own, name, 'package.json')))
    if (!locked?.integrity || locked.version !== version || installed.version !== version ||
        guestLock.packages[key]?.integrity !== locked.integrity) {
      throw new Error(`Workspace peer differs from the locked Android guest: ${name}`)
    }
  }
  for (const entry of await readdir(own)) if (entry !== '@qvac') await symlink(path.join(own, entry), path.join(modules, entry))
  for (const entry of await readdir(path.join(own, '@qvac'))) {
    const from = path.join(own, '@qvac', entry); const to = path.join(qvac, entry)
    if (entry === 'core') { await cp(from, to, { recursive: true }); await patchCore(to) }
    else await symlink(from, to)
  }
  // Stage production packages as units. The Android bundle does not depend on
  // terminal diagnostics, test fixtures, or a second list of agent files.
  for (const parent of ['workspace-agent', 'native-guest']) {
    await mkdir(path.join(directory, parent))
    await cp(path.join(root, parent, 'package.json'), path.join(directory, parent, 'package.json'))
    await cp(path.join(root, parent, 'src'), path.join(directory, parent, 'src'), { recursive: true })
  }
}

export async function stageLockedGuest(directory, offline) {
  const modules = await installLockedPackages(directory, offline)
  await stage(directory, modules)
  return modules
}

async function writeReviewFraming(assets) {
  const { desktopPromptContract } = await import('../workspace-agent/src/agent-question.mjs')
  const frames = desktopPromptContract()
  await writeFile(path.join(assets, 'qboard-prompt-frames.json'), JSON.stringify(frames))
}

async function buildAndroid(output, sdkAddons, offline) {
  const assets = path.join(output, 'assets')
  const jni = path.join(output, 'jni')
  const directory = await mkdtemp(path.join(os.tmpdir(), 'qboard-mobile-guest-'))
  try {
    const modules = await stageLockedGuest(directory, offline)
    const entry = 'native-guest/src/worker.mjs'
    const host = 'android-arm64'
    const out = path.join(directory, 'addons')
    const bundle = path.join(directory, 'qboard-native-agent.bundle')
    const run = (bin, ...args) => execFileSync(process.execPath,
      [path.join(modules, bin, 'bin.js'), ...args], { cwd: directory, stdio: 'inherit' })
    run('bare-pack', '--linked', '--host', host, '--format', 'bundle', '--out', bundle, entry)
    run('bare-link', '--host', host, '--out', out, entry)
    await mkdir(assets, { recursive: true })
    await writeReviewFraming(assets)
    const outputAbi = path.join(jni, abi)
    await mkdir(outputAbi, { recursive: true })
    let reused = 0; let extra = 0
    const sdkNames = new Set(await readdir(path.join(sdkAddons, abi)))
    const sonames = new Map()
    for (const name of sdkNames) {
      if (!name.endsWith('.so')) continue
      const soname = addonSoname(await readFile(path.join(sdkAddons, abi, name)))
      if (soname) sonames.set(soname, name)
    }
    for (const name of await readdir(path.join(out, abi))) {
      if (!/^lib[a-zA-Z0-9_.-]+\.so$/.test(name)) throw new Error('Unexpected addon name')
      if (/ffmpeg|gpac|image|pdfium|onnx|audiogen|asr|tts|llm|diffusion|vla/i.test(name))
        throw new Error(`Delegation-only guest unexpectedly links a media or inference engine: ${name}`)
      const library = path.join(out, abi, name)
      if (sdkNames.has(name)) {
        if (!equivalentElfLoads(await readFile(library), await readFile(path.join(sdkAddons, abi, name))))
          throw new Error(`Native guest addon conflicts with pinned SDK: ${name}`)
        reused++
      } else {
        const soname = addonSoname(await readFile(library))
        if (!soname || sonames.has(soname)) throw new Error(`Native guest SONAME collision: ${name}`)
        sonames.set(soname, name)
        await cp(library, path.join(outputAbi, name)); extra++
      }
    }
    await cp(bundle, path.join(assets, path.basename(bundle)))
    const legalTools = pathToFileURL(path.join(directory, 'native-guest/src/legal-assets.mjs'))
    const { writeGuestAttributions } = await import(legalTools.href)
    await writeGuestAttributions({ bundleFile: bundle, stage: directory,
      lockFile: path.join(source, 'package-lock.json'), assets, pin,
      evidence: provenance.packages,
      canonicalLicenses: provenance.canonicalLicenses.map((entry) => ({ ...entry, file: path.join(source, 'licenses', entry.file) })),
      derivedAttributions: provenance.derivedAttributions.map((entry) => ({ ...entry, file: path.join(source, 'licenses', entry.file) })) })
    console.log(`Android guest bundle: ${reused} reused SDK libraries, ${extra} guest libraries`)
  } finally { await rm(directory, { recursive: true, force: true }) }
}

// Gradle consumes both directories from one generation after this task succeeds.
async function publishAndroid(output, sdkAddons, offline) {
  const parent = path.dirname(output)
  await mkdir(parent, { recursive: true })
  const stage = await mkdtemp(path.join(parent, '.mobile-guest-'))
  const next = path.join(stage, 'next')
  const previous = path.join(stage, 'previous')
  let keepPrevious = false
  try {
    await buildAndroid(next, sdkAddons, offline)
    const existing = await readdir(output).catch(error => {
      if (error.code === 'ENOENT') return null
      throw error
    })
    if (existing?.some(name => name !== 'assets' && name !== 'jni'))
      throw new Error('Guest output directory contains unrelated files')
    if (existing) await rename(output, previous)
    try {
      await rename(next, output)
    } catch (error) {
      if (existing) {
        keepPrevious = true
        await rename(previous, output)
        keepPrevious = false
      }
      throw error
    }
  } finally {
    if (!keepPrevious) await rm(stage, { recursive: true, force: true })
  }
}

// Older Node versions leave import.meta.main undefined. A direct invocation
// must reject that runtime rather than exit without staging the Android guest.
const directInvocation = import.meta.main ??
  (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url))
if (directInvocation) {
  if (import.meta.main === undefined) {
    throw new Error('Android guest preparation requires Node.js 22.21+ on 22.x or Node.js 24.9+')
  }
  const [command, ...options] = process.argv.slice(2)
  const offline = options.at(-1) === '--offline'
  if (offline) options.pop()
  if (command !== 'android' || options.length !== 2)
    throw new Error('Usage: prepare.mjs android OUTPUT_DIRECTORY SDK_ADDONS [--offline]')
  await publishAndroid(path.resolve(options[0]), path.resolve(options[1]), offline)
}
