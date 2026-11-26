package com.opendroid.ai.di

import com.opendroid.ai.core.mind.AndroidMindBody
import com.opendroid.ai.core.mind.EngineMindSelf
import com.opendroid.ai.core.mind.MindAlarm
import com.opendroid.ai.core.mind.MindBody
import com.opendroid.ai.core.mind.MindLink
import com.opendroid.ai.core.mind.MindSelf
import com.opendroid.ai.core.mind.VeniceMindLink
import com.opendroid.ai.core.service.HerClock
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * The parts of her mind as one stream of beats (core/mind): her brain behind [MindLink] (Venice
 * now; her pod later replaces only this binding), her persistent self, her body and her clock. With them
 * [com.opendroid.ai.core.mind.HerMindFactory] makes her mind from her voice and her ears.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class MindModule {

    @Binds
    abstract fun bindMindLink(link: VeniceMindLink): MindLink

    @Binds
    abstract fun bindMindSelf(self: EngineMindSelf): MindSelf

    @Binds
    abstract fun bindMindBody(body: AndroidMindBody): MindBody

    /** Her clock: the phone's exact alarm for her beats of her own time while it dozes. */
    @Binds
    abstract fun bindMindAlarm(clock: HerClock): MindAlarm
}
