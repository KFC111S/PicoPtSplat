package com.jiarui.photosplat.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Stage 里点「切割」时，把任务 id 传给「生成」窗口，由它打开切割画布。 */
object CutRequest {
    var jobId: String? by mutableStateOf(null)
        private set

    fun request(jobId: String) {
        this.jobId = jobId
    }

    fun consume(): String? {
        val id = jobId
        jobId = null
        return id
    }
}
