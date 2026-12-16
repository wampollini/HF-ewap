package com.hfewap.app.data

data class PropagationSample(
    val bandMhz: Int,
    val regionName: String,
    val transmissionMode: String,
    val latitude: Double,
    val longitude: Double,
    val snrDb: Int,
    val foF2Mhz: Double,
    val kpIndex: Int
)
