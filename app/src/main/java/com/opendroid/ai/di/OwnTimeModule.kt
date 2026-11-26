package com.opendroid.ai.di

import android.content.Context
import android.util.Log
import com.opendroid.ai.core.mind.MindPresence
import com.opendroid.ai.core.persona.OwnTimeAlarm
import com.opendroid.ai.core.service.OwnTimeWorker
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hands the persona the one thing it cannot do itself: wake the phone at the time stored for
 * her own time. The alarm is scheduled work ([OwnTimeWorker]). While her mind runs as one
 * stream the work is only its backstop (her sleep, and a look in case her mind's timer stood
 * still), so it is kept at the backstop's pace whatever is stored ([OwnTimeWorker.armAt]).
 */
@Module
@InstallIn(SingletonComponent::class)
object OwnTimeModule {

    @Provides
    @Singleton
    fun provideOwnTimeAlarm(@ApplicationContext context: Context, mind: MindPresence): OwnTimeAlarm = OwnTimeAlarm { atMillis ->
        try {
            OwnTimeWorker.arm(context, OwnTimeWorker.armAt(atMillis, streamRuns = mind.live, nowMillis = System.currentTimeMillis()))
        } catch (e: Exception) {
            // The stored time is still the truth: the alarm is set from it again when the service next starts.
            Log.w("OwnTimeModule", "The alarm for her next moment was not set: ${e.javaClass.simpleName}")
        }
    }
}
