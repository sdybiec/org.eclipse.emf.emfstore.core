/** After how long without any sign of life a connection counts as broken. The server gives one every 20 seconds. */
const SILENCE_MS = 60_000;
const FIRST_PAUSE_MS = 1_000;
const LONGEST_PAUSE_MS = 60_000;

export interface EventOptions {
  readonly open: (signal: AbortSignal) => Promise<Response>;
  readonly signal: AbortSignal;
  readonly onOpen: () => Promise<void>;
  readonly onVersion: () => Promise<void>;
  readonly onDeleted: () => void;
  /** @returns whether to go on */
  readonly onError: (error: Error) => boolean;
}

/**
 * Reads the server's events and connects again when that ends. This isn't the browser's EventSource because that can't
 * send the session in a header, and in an address it would end up in logs.
 */
export async function readEvents(options: EventOptions): Promise<void> {
  let pause = FIRST_PAUSE_MS;
  while (!options.signal.aborted) {
    const connection = new AbortController();
    const stop = (): void => connection.abort();
    options.signal.addEventListener("abort", stop);
    let silence = setTimeout(stop, SILENCE_MS);
    try {
      const answer = await options.open(connection.signal);
      await options.onOpen();
      pause = FIRST_PAUSE_MS;
      for await (const text of blocks(answer, () => {
        clearTimeout(silence);
        silence = setTimeout(stop, SILENCE_MS);
      })) {
        const event = /^event: *(.*)$/m.exec(text)?.[1];
        if (event === "version") {
          await options.onVersion();
        } else if (event === "deleted") {
          options.onDeleted();
          return;
        }
      }
    } catch (error) {
      if (options.signal.aborted) {
        return;
      }
      // silence is an ordinary end: a laptop slept, or a proxy dropped the connection
      const problem = error instanceof Error ? error : new Error(String(error));
      if (!connection.signal.aborted && !options.onError(problem)) {
        return;
      }
    } finally {
      clearTimeout(silence);
      options.signal.removeEventListener("abort", stop);
      connection.abort();
    }
    // spread out, so that all clients don't come back at once after a restart of the server
    await wait(pause * (0.5 + Math.random() / 2), options.signal);
    pause = Math.min(pause * 2, LONGEST_PAUSE_MS);
  }
}

/** Splits the answer at empty lines, which end an event. */
async function* blocks(answer: Response, onData: () => void): AsyncGenerator<string> {
  if (answer.body === null) {
    return;
  }
  const reader = answer.body.pipeThrough(new TextDecoderStream()).getReader();
  let waiting = "";
  for (;;) {
    const { done, value } = await reader.read();
    if (done) {
      return;
    }
    onData();
    waiting += value;
    for (let end = waiting.indexOf("\n\n"); end >= 0; end = waiting.indexOf("\n\n")) {
      yield waiting.slice(0, end);
      waiting = waiting.slice(end + 2);
    }
  }
}

function wait(milliseconds: number, signal: AbortSignal): Promise<void> {
  return new Promise((resolve) => {
    const timer = setTimeout(done, milliseconds);
    function done(): void {
      clearTimeout(timer);
      signal.removeEventListener("abort", done);
      resolve();
    }
    signal.addEventListener("abort", done);
  });
}
