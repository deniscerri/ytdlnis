package com.deniscerri.ytdl.core.stream

import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.StandardCharsets

internal class StreamGobbler(
    private val buffer: StringBuffer,
    private val stream: InputStream,
    private val onLine: ((String) -> Unit)? = null
) : Thread() {
    init {
        start()
    }

    override fun run() {
        try {
            val `in`: Reader = InputStreamReader(stream, StandardCharsets.UTF_8)
            var nextChar: Int
            val line = StringBuilder()
            while (`in`.read().also { nextChar = it } != -1) {
                val c = nextChar.toChar()
                buffer.append(c)
                if (onLine == null) continue
                if (c == '\n' || c == '\r') {
                    if (line.isNotBlank()) onLine.invoke(line.toString())
                    line.clear()
                } else {
                    line.append(c)
                }
            }
            if (line.isNotBlank()) onLine?.invoke(line.toString())
        } catch (e: IOException) {
            Log.e(TAG, "failed to read stream", e)
        }
    }

    companion object {
        private val TAG = StreamGobbler::class.java.simpleName
    }
}