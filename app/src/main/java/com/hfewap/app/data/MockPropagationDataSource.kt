package com.hfewap.app.data

class MockPropagationDataSource {
    fun getSamples(bandMhz: Int): List<PropagationSample> {
        return listOf(
            PropagationSample(
                bandMhz = bandMhz,
                regionName = "Fallback Zone A",
                transmissionMode = "DIGITALE",
                latitude = 42.8,
                longitude = 11.9,
                snrDb = 20,
                foF2Mhz = 5.8,
                kpIndex = 3
            ),
            PropagationSample(
                bandMhz = bandMhz,
                regionName = "Fallback Zone B",
                transmissionMode = "CW",
                latitude = 41.5,
                longitude = 13.4,
                snrDb = 16,
                foF2Mhz = 5.1,
                kpIndex = 4
            ),
            PropagationSample(
                bandMhz = bandMhz,
                regionName = "Fallback Zone C",
                transmissionMode = "FONIA",
                latitude = 40.9,
                longitude = 14.2,
                snrDb = 11,
                foF2Mhz = 4.7,
                kpIndex = 5
            )
        )
    }
}
