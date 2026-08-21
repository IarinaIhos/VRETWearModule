package com.iarinaihos.vret.data.channel

import kotlinx.coroutines.flow.Flow

interface MobileChannelDataSource {
    fun getPpgStream(): Flow<String>
    fun getAccelStream(): Flow<String>
}
