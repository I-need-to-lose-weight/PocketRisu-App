package com.pocketrisu.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class PocketRisuApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)

        // The live notification: updated about once a second, so it must never
        // make a sound. Not IMPORTANCE_MIN: a Live Update needs more than that.
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_LIVE, "응답 생성 중", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "응답을 생성하는 동안 Now Bar와 상태 표시줄에 진행 상황을 보여 줍니다."
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, "응답 완료", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "앱이 백그라운드에 있을 때 응답이 끝나면 알립니다."
            }
        )

        // Notifications outlive a killed process: one still marked ongoing at
        // launch belongs to a page that died with it.
        GenerationTracker.init(this)
        GenerationTracker.endLeftovers()
    }

    companion object {
        const val CHANNEL_LIVE = "generation_live"
        const val CHANNEL_DONE = "generation_done"
    }
}
