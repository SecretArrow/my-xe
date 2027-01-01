package com.secretarrow.myxe.core.work;

import com.secretarrow.myxe.core.log.LogEntry;

/** Engine callbacks. All methods are invoked from the engine thread; RunManager re-dispatches to the main thread. */
public interface EngineListener {
    void onLog(LogEntry entry);

    void onProgress(RunProgress progress);

    void onFinished(RunProgress progress);
}
