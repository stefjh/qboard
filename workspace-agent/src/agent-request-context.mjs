const fail = () => { throw new Error('INVALID_REQUEST') }

function offsetSeconds(offset) {
  if (offset === 'Z') return 0
  const parts = /^([+-])(\d{2}):([0-5]\d)(?::([0-5]\d))?$/.exec(offset)
  if (!parts) fail()
  const seconds = Number(parts[2]) * 3600 + Number(parts[3]) * 60 + Number(parts[4] ?? 0)
  if (seconds > 18 * 3600) fail()
  return parts[1] === '-' ? -seconds : seconds
}

function timestamp(value, utc) {
  if (typeof value !== 'string' || value.length > 48) fail()
  const parts = /^(\d{4})-(\d{2})-(\d{2})T([01]\d|2[0-3]):([0-5]\d)(?::([0-5]\d)(?:\.(\d{1,9}))?)?(Z|[+-]\d{2}:\d{2}(?::\d{2})?)$/.exec(value)
  if (!parts || (utc && (!parts[6] || parts[8] !== 'Z'))) fail()
  const [year, month, day, hour, minute] = parts.slice(1, 6).map(Number)
  if (year < 1970 || month < 1 || month > 12 || day < 1 || day > new Date(Date.UTC(year, month, 0)).getUTCDate()) fail()
  // Java permits offsets with seconds; JavaScript Date.parse only accepts minutes.
  const second = Date.UTC(year, month - 1, day, hour, minute, Number(parts[6] ?? 0)) / 1000 - offsetSeconds(parts[8])
  return { second, fraction: (parts[7] ?? '').padEnd(9, '0'), offset: parts[8] }
}

/** Kotlin captures the zone and offset together. Verify fixed offsets directly,
 * without asking the desktop's timezone database to reinterpret the phone clock. */
export function agentRequestContext(value) {
  if (!value || Array.isArray(value) || Object.keys(value).sort().join(',') !== 'instant,localDateTime,timeZone' ||
      typeof value.timeZone !== 'string' || value.timeZone.length > 128) fail()
  const instant = timestamp(value.instant, true)
  const local = timestamp(value.localDateTime, false)
  if (instant.second !== local.second || instant.fraction !== local.fraction) fail()
  if (/^[+-]/.test(value.timeZone) || value.timeZone === 'Z') {
    if (value.timeZone !== local.offset) fail()
  } else if (!/^[A-Za-z][A-Za-z0-9_+/:.-]*$/.test(value.timeZone)) fail()
  return Object.freeze({ instant: value.instant, timeZone: value.timeZone, localDateTime: value.localDateTime })
}
