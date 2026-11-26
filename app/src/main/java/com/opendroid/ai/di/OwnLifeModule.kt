package com.opendroid.ai.di

import com.opendroid.ai.core.life.OwnLife
import com.opendroid.ai.core.life.OwnLifeLink
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Hands her engine the one door to her own life ([OwnLifeLink]): the ledger that counts
 * her own calls, the log of what she did on her own, her wonders, and her own stop of an
 * outing. Her engine holds none of them itself.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class OwnLifeModule {

    @Binds
    abstract fun bindOwnLife(life: OwnLife): OwnLifeLink
}
