/**
 * Runs a host call with its own AbortSignal: the signal is aborted when the caller cancels or the deadline passes,
 * so the host can stop the (paid) provider request too. Listeners and timers are always removed.
 */
export const withDeadline = <T>(
  run: (signal: AbortSignal) => Promise<T> | T,
  options: { signal?: AbortSignal; timeoutMs: number; onTimeout: () => Error },
): Promise<T> => {
  const controller = new AbortController()
  const outer = options.signal
  return new Promise<T>((resolve, reject) => {
    let settled = false
    const timer = setTimeout(() => {
      if (settled) return
      finish()
      const error = options.onTimeout()
      controller.abort(error)
      reject(error)
    }, options.timeoutMs)
    const onAbort = () => {
      if (settled) return
      finish()
      controller.abort(outer?.reason)
      reject(new DOMException('aborted', 'AbortError'))
    }
    function finish() {
      settled = true
      clearTimeout(timer)
      outer?.removeEventListener('abort', onAbort)
    }
    if (outer?.aborted) { onAbort(); return }
    outer?.addEventListener('abort', onAbort, { once: true })
    Promise.resolve()
      .then(() => {
        controller.signal.throwIfAborted()
        return run(controller.signal)
      })
      .then((value) => { if (!settled) { finish(); resolve(value) } }, (error: unknown) => { if (!settled) { finish(); reject(error) } })
  })
}
