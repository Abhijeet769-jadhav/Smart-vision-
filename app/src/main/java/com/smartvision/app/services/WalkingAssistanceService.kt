package com.smartvision.app.services

import android.app.Service
import android.content.Intent
import android.os.IBinder

class WalkingAssistanceService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
