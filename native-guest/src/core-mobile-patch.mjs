import { createHash } from 'node:crypto'

/** A reviewed source compatibility patch, not a claim of an upstream Android
 * API. Fail before bundling when the pinned vendor code or patch shape changes. */
export function patchMobileCore(manifest, source, pin) {
  if (pin.schemaVersion !== 1 || pin.compatibilityPatch !== 'delegation-only-mobile-guest-v2' ||
      manifest.name !== pin.corePackage || manifest.version !== pin.coreVersion ||
      manifest.exports['./mobile-guest']) throw new Error('Unreviewed Core package')
  if (createHash('sha256').update(source).digest('hex') !== pin.coreSourceSha256)
    throw new Error('Core source checksum differs')
  const replace = (needle, replacement) => {
    if (source.split(needle).length !== 2) throw new Error('Unreviewed Core change')
    source = source.replace(needle, replacement)
  }
  replace('    _blobServer = null;', '    _blobServer = null;\n    _blobHttp;')
  replace('network = undefined }) {\n        super();',
    'network = undefined, blobHttp = true }) {\n        super();\n        this._blobHttp = blobHttp;')
  const first = '            this._blobServer = new CoreBlobServer('
  const last = '            await this._blobServer.ready();'
  const start = source.indexOf(first)
  const end = source.indexOf(last, start)
  if (start < 0 || end < start || source.indexOf(first, start + first.length) !== -1)
    throw new Error('Core blob host moved')
  const through = end + last.length
  source = source.slice(0, start) + '            if (this._blobHttp) {\n' +
    source.slice(start, through).split('\n').map((line) => '    ' + line).join('\n') +
    '\n            }' + source.slice(through)
  source = `// Modified by QBoard: ${pin.compatibilityPatch}; see assets/licenses/qvac-core-MODIFICATIONS.txt.\n` + source
  return { source, manifest: { ...manifest, qboardCompatibilityPatch: pin.compatibilityPatch, exports: { ...manifest.exports,
    './mobile-guest': './dist-lib/mobile-guest.js' } } }
}

/** Narrow a barrel import without changing the imported public symbol. */
export function narrowGuestImport(source, change) {
  if (createHash('sha256').update(source).digest('hex') !== change.sha256)
    throw new Error('Unreviewed guest import source')
  for (const replacement of change.replacements ?? [change]) {
    if (source.split(replacement.from).length !== 2) throw new Error('Unreviewed guest import scope')
    source = source.replace(replacement.from, replacement.to)
  }
  return '// Modified by QBoard: delegation-only guest disables local media engines.\n' + source
}

/** Disabled phone processors must be declared capabilities that fail, never a
 * missing shared library or a decoder that silently returns the input bytes. */
export function requireGuestModule(source, change) {
  if (createHash('sha256').update(source).digest('hex') !== change.sha256)
    throw new Error('Unreviewed guest capability source')
}

// Core may choose any connected sibling when the agent's provider is away.
// A device grant narrows its ordinary choice before creating or appending to a chat.
export function patchRunnerSelection(source, pin) {
  const start = '    const batch = mesh.batch();'
  if (createHash('sha256').update(source).digest('hex') !== pin.coreSendSha256 ||
      source.split(start).length !== 2) throw new Error('Unreviewed Core runner selection')
  return `// Modified by QBoard: constrain device-mode sends to the approved project and runner.
import b4a from 'b4a';
let binding = null;
export function pinDesktopRunner(value) { binding = value; }
` + source.replace(start, `    if (binding && existing && existing.agentId !== binding.agent) throw new Error('PROVIDER_CHANGED');
    if (binding && (b4a.toHex(mesh.key) !== binding.project || agentId !== binding.agent ||
        !runner || b4a.toHex(runner) !== binding.provider)) throw new Error('PROVIDER_OFFLINE');
` + start)
}
