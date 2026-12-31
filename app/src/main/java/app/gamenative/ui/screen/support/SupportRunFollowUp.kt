package app.gamenative.ui.screen.support

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.gamenative.utils.DebugReportUtils
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object SupportRunFollowUp {

    data class Offer(
        val appId: String,
        val conversationId: String,
        val reportDir: String,
    )

    val offer = mutableStateOf<Offer?>(null)

    private val skippedReports = ConcurrentHashMap.newKeySet<String>()
    private val reviewingAppIds = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun beginReview(appId: String) {
        if (appId.isEmpty()) return
        reviewingAppIds.add(appId)
        synchronized(this) {
            if (offer.value?.appId == appId) offer.value = null
        }
    }

    fun endReview(appId: String, skipReportDir: String? = null) {
        if (!skipReportDir.isNullOrEmpty()) skipReport(skipReportDir)
        if (appId.isNotEmpty()) reviewingAppIds.remove(appId)
    }

    fun skipReport(reportDirPathOrName: String) {
        val name = File(reportDirPathOrName).name
        if (name.isEmpty()) return
        skippedReports.add(name)
        synchronized(this) {
            if (offer.value?.let { File(it.reportDir).name } == name) offer.value = null
        }
    }

    internal fun isOfferEligible(appId: String, reportDirName: String, lastUploadAt: Long): Boolean {
        if (appId in reviewingAppIds || reportDirName in skippedReports) return false
        val createdAt = reportDirName.removePrefix("${appId}_").toLongOrNull() ?: return false
        return createdAt > lastUploadAt
    }

    fun offerLastRun(context: Context, appId: String, conversationId: String, lastUploadAt: Long) {
        if (offer.value != null || appId in reviewingAppIds) return
        val appContext = context.applicationContext
        scope.launch {
            val dir = withContext(Dispatchers.IO) { DebugReportUtils.newestReport(appContext, appId) } ?: return@launch
            synchronized(this@SupportRunFollowUp) {
                if (isOfferEligible(appId, dir.name, lastUploadAt) && offer.value == null) {
                    offer.value = Offer(
                        appId = appId,
                        conversationId = conversationId,
                        reportDir = dir.absolutePath,
                    )
                }
            }
        }
    }

    fun dismiss(conversationId: String) {
        val reportDir = synchronized(this) {
            val current = offer.value ?: return
            if (current.conversationId != conversationId) return
            offer.value = null
            current.reportDir
        }
        skipReport(reportDir)
    }

    fun clear(conversationId: String) {
        synchronized(this) {
            if (offer.value?.conversationId == conversationId) offer.value = null
        }
    }

    internal fun resetForTest() {
        synchronized(this) {
            offer.value = null
        }
        skippedReports.clear()
        reviewingAppIds.clear()
    }
}
