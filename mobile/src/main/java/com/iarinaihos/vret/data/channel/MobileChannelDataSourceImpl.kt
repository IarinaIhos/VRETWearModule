package com.iarinaihos.vret.data.channel

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.tasks.await
import java.io.BufferedReader
import java.io.InputStreamReader

class MobileChannelDataSourceImpl(private val context: Context) : MobileChannelDataSource {

    private val _ppgStream = MutableSharedFlow<String>(extraBufferCapacity = 256)
    private val _accelStream = MutableSharedFlow<String>(extraBufferCapacity = 256)

    override fun getPpgStream(): Flow<String> = _ppgStream.asSharedFlow()
    override fun getAccelStream(): Flow<String> = _accelStream.asSharedFlow()

    /** Reads a channel of newline-delimited JSON line by line until the watch closes it */
    suspend fun handleChannelOpened(channel: ChannelClient.Channel) {
        val sink = when (channel.path) {
            PATH_PPG -> _ppgStream
            PATH_ACCEL -> _accelStream
            else -> {
                Log.w(TAG, "Ignoring channel on unexpected path: ${channel.path}")
                return
            }
        }

        Log.d(TAG, "Channel opened: ${channel.path}")
        var lines = 0
        try {
            val inputStream = Wearable.getChannelClient(context).getInputStream(channel).await()
            BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    sink.emit(line)
                    lines++
                    line = reader.readLine()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Channel ${channel.path} ended: ${e.message}")
        } finally {
            Log.d(TAG, "Channel ${channel.path} closed after $lines packets")
        }
    }

    /** Injection points for the simulator, so synthetic packets travel the same parsing
     * path as real ones*/
    suspend fun emitPpgLine(json: String) = _ppgStream.emit(json)

    suspend fun emitAccelLine(json: String) = _accelStream.emit(json)

    private companion object {
        const val TAG = "VRET"
        const val PATH_PPG = "/ppg"
        const val PATH_ACCEL = "/accel"
    }
}
