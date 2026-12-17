package cn.ppps.forwarder.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.gson.Gson
import cn.ppps.forwarder.R
import cn.ppps.forwarder.database.AppDatabase
import cn.ppps.forwarder.entity.result.SendResponse
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.Worker
import com.xuexiang.xutil.data.DateUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

class UpdateLogsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val sendResponseJson = inputData.getString(Worker.UPDATE_LOGS)
            val sendResponse = Gson().fromJson(sendResponseJson, SendResponse::class.java)
            if (sendResponse.logId == 0L) {
                Log.e("UpdateLogsWorker", "UpdateLogsWorker error: logId is 0")
                return@withContext Result.failure()
            }
            // Work queued by older versions can contain raw traces. Keep its final status only.
            if (sendResponse.status >= 0) {
                val detail = if (inputData.getBoolean(Worker.UPDATE_LOGS_SUMMARY_ONLY, false)) {
                    sendResponse.response
                } else {
                    applicationContext.getString(if (sendResponse.status == 2) R.string.request_succeeded else R.string.request_failed)
                }
                val time = DateUtils.getNowString(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()))
                AppDatabase.getInstance(applicationContext).logsDao()
                    .finishLegacy(sendResponse.logId, sendResponse.status, "$detail\nAt $time")
            }

            return@withContext Result.success()
        } catch (e: Exception) {
            return@withContext Result.failure()
        }
    }

}