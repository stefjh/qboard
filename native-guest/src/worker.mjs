import { openMobileGuest } from '@qvac/core/mobile-guest'
import { decodeMeshInvite } from '@qvac/core/invite'
import fs from 'bare-fs/promises'
import { fileConversationStore } from '../../workspace-agent/src/mobile-api.mjs'
import { deviceStorage } from './account-device.mjs'
import { JsonChannel } from './json-channel.cjs'
import { serveNativeGuest } from './session.mjs'

const [storagePath, mode, budget] = Bare.argv.slice(-3)
try {
  await serveNativeGuest(new JsonChannel(Bare.IPC), {
    storagePath, mode, budget: Number(budget), openGuest: openMobileGuest, decodeInvite: decodeMeshInvite,
    accountStorage: deviceStorage(fs, storagePath),
    conversationStore: fileConversationStore(fs, storagePath)
  })
} finally { Bare.IPC.end() }
