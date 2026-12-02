import { unavailableGuestMedia } from './capability-unavailable.mjs'

// Core uses these MIME types to classify records even when image decoding is unavailable.
export const IMAGE_MIMES = new Set([
  'image/jpeg', 'image/jpg', 'image/png', 'image/webp', 'image/gif', 'image/bmp',
  'image/x-ms-bmp', 'image/heic', 'image/heif', 'image/avif', 'image/tiff', 'image/tif'
])
export async function normalizeImageForModel() { unavailableGuestMedia() }
export async function rasterToModelJpeg() { unavailableGuestMedia() }
