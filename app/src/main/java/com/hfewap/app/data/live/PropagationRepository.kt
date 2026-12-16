package com.hfewap.app.data.live

import com.hfewap.app.data.MockPropagationDataSource
import com.hfewap.app.data.PropagationSample

class PropagationRepository(
    private val mockSource: MockPropagationDataSource = MockPropagationDataSource(),
    private val liveAdapter: LiveDataAdapter = HfDxViewLiveDataAdapter()
) {
    fun getMockSamples(selectedBandMhz: Int): List<PropagationSample> = mockSource.getSamples(selectedBandMhz)

    suspend fun getLiveSamples(
        userLatitude: Double?,
        userLongitude: Double?,
        selectedBandMhz: Int
    ): List<PropagationSample> = liveAdapter.fetchSamples(userLatitude, userLongitude, selectedBandMhz)
}
