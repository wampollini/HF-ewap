package com.hfewap.app.data.live

import com.hfewap.app.data.PropagationSample

interface LiveDataAdapter {
    suspend fun fetchSamples(
        userLatitude: Double?,
        userLongitude: Double?,
        selectedBandMhz: Int
    ): List<PropagationSample>
}
