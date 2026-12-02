/** This guest submits text to another device. It never hosts a media pipeline. */
export function unavailableGuestMedia() {
  const error = new Error('PHONE_MEDIA_NOT_SUPPORTED')
  error.code = 'PHONE_MEDIA_NOT_SUPPORTED'
  throw error
}
