package com.shilapi.xcertplay.hud

import kotlin.math.abs

/**
 * Full Pioneer meter direction vocabulary, reimplemented from the V35 navigation HUD map.
 *
 * The meter's own constants in MeterServiceController distinguish the Tencent protocol
 * (protocol 0, codes 1..90) from the original navigation protocol (protocol != 0, 1000-series).
 * Callers choose the protocol from the active map source instead of hard-coding one for both.
 */
internal object PioneerDirectionCodes {
    const val PROTOCOL_TENCENT = 0
    const val PROTOCOL_AUTONAVI = 1

    fun protocolForMeterType(meterType: Int): Int =
        if (meterType == 2) PROTOCOL_TENCENT else PROTOCOL_AUTONAVI

    fun code(
        appleType: Int,
        drivingSide: Int,
        hasAngle: Boolean,
        exitAngle: Int,
        protocol: Int,
    ): Int {
        val leftHand = drivingSide == 1
        val roundabout = appleType in 28..46
        if (appleType == 6 || appleType == 7 || appleType == 19 || roundabout) {
            val exit = if (roundabout) appleType - 27 else 0
            val validAngle = hasAngle && exitAngle in -180..180
            if (appleType == 19) return if (leftHand) 1028 else 1024
            if (validAngle) {
                var result = if (leftHand) 1025 else 1021
                val magnitude = abs(exitAngle)
                result += when {
                    magnitude >= 135 -> 3
                    magnitude <= 45 -> 2
                    exitAngle < 0 -> 0
                    else -> 1
                }
                return result
            }
            if (appleType == 7) return if (leftHand) 1018 else 1012
            if (leftHand) return if (exit in 1..10) 1017 else 51
            if (protocol == PROTOCOL_TENCENT && exit in 1..9) return exit + 50
            return if (exit in 1..10) 1011 else 51
        }
        return when (appleType) {
            1 -> code(2, protocol)
            2 -> code(3, protocol)
            3, 5 -> code(1, protocol)
            4, 18, 26 -> uturnCode(hasAngle, exitAngle, leftHand, protocol)
            8 -> if (hasAngle) angleCode(exitAngle, protocol) else code(if (leftHand) 12 else 13, protocol)
            9, 11, 51 -> if (hasAngle) angleCode(exitAngle, protocol) else code(1, protocol)
            10, 12, 24, 25, 27 -> code(16, protocol)
            13, 22, 52 -> code(12, protocol)
            14, 23, 53 -> code(13, protocol)
            16 -> if (hasAngle) angleCode(exitAngle, protocol) else code(1, protocol)
            20 -> code(2, protocol)
            21 -> code(3, protocol)
            47 -> code(6, protocol)
            48 -> code(7, protocol)
            49 -> code(4, protocol)
            50 -> code(5, protocol)
            else -> 0
        }
    }

    private fun uturnCode(hasAngle: Boolean, exitAngle: Int, leftHand: Boolean, protocol: Int): Int {
        if (hasAngle) {
            if (exitAngle < 0) return code(14, protocol)
            if (exitAngle > 0) return code(15, protocol)
        }
        return code(if (leftHand) 15 else 14, protocol)
    }

    private fun angleCode(angle: Int, protocol: Int): Int = when {
        abs(angle) <= 11 -> code(1, protocol)
        angle in -33..-12 -> code(8, protocol)
        angle in 12..33 -> code(10, protocol)
        angle in -56..-34 -> code(4, protocol)
        angle in 34..56 -> code(5, protocol)
        angle in -78..-57 -> code(9, protocol)
        angle in 57..78 -> code(11, protocol)
        angle in -112..-79 -> code(2, protocol)
        angle in 79..112 -> code(3, protocol)
        angle < -112 -> code(6, protocol)
        else -> code(7, protocol)
    }

    private fun code(index: Int, protocol: Int): Int {
        val tencent = protocol == PROTOCOL_TENCENT
        return when (index) {
            1 -> if (tencent) 1 else 1009
            2 -> if (tencent) 2 else 1002
            3 -> if (tencent) 3 else 1003
            4 -> if (tencent) 10 else 1004
            5 -> if (tencent) 20 else 1005
            6 -> if (tencent) 30 else 1006
            7 -> if (tencent) 40 else 1007
            8 -> 17
            9 -> 14
            10 -> 26
            11 -> 24
            12 -> 18
            13 -> 28
            14 -> if (tencent) 4 else 1008
            15 -> if (tencent) 87 else 1019
            16 -> if (tencent) 60 else 1015
            else -> 0
        }
    }

    fun name(code: Int): String = NAMES[code] ?: "METER_GUIDE_DIRECTION_$code"

    private val NAMES: Map<Int, String> = mapOf(
        0 to "METER_GUIDE_DIRECTION_INVALID",
        1 to "METER_GUIDE_DIRECTION_FRONT",
        2 to "METER_GUIDE_DIRECTION_LEFT",
        3 to "METER_GUIDE_DIRECTION_RIGHT",
        4 to "METER_GUIDE_DIRECTION_BACK",
        5 to "METER_GUIDE_DIRECTION_ISLAND_IN",
        6 to "METER_GUIDE_DIRECTION_MAININ_HROAD",
        7 to "METER_GUIDE_DIRECTION_SIDEIN_HROAD",
        8 to "METER_GUIDE_DIRECTION_3BRANCH_CENTER",
        10 to "METER_GUIDE_DIRECTION_LEFT_FRONT_1",
        11 to "METER_GUIDE_DIRECTION_LEFT_MAININ",
        12 to "METER_GUIDE_DIRECTION_LEFT_SIDE",
        13 to "METER_GUIDE_DIRECTION_3BRANCH_LEFT",
        14 to "METER_GUIDE_DIRECTION_3BRANCH_LEFT_SIDE_LEFTEST",
        15 to "METER_GUIDE_DIRECTION_3BRANCH_LEFT_SIDE_MIDDLE",
        16 to "METER_GUIDE_DIRECTION_4BRANCH_LEFT_SIDE_LEFTEST",
        17 to "METER_GUIDE_DIRECTION_4BRANCH_LEFT_SIDE_SECOND",
        18 to "METER_GUIDE_DIRECTION_2BRANCH_LEFT",
        20 to "METER_GUIDE_DIRECTION_RIGHT_FRONT_1",
        21 to "METER_GUIDE_DIRECTION_RIGHT_SIDEIN",
        22 to "METER_GUIDE_DIRECTION_RIGHT_SIDE",
        23 to "METER_GUIDE_DIRECTION_3BRANCH_RIGHT",
        24 to "METER_GUIDE_DIRECTION_3BRANCH_RIGHT_SIDE_RIGHTEST",
        25 to "METER_GUIDE_DIRECTION_3BRANCH_RIGHT_SIDE_MIDDLE",
        26 to "METER_GUIDE_DIRECTION_4BRANCH_RIGHT_SIDE_SECOND",
        27 to "METER_GUIDE_DIRECTION_4BRANCH_RIGHT_SIDE_RIGHTEST",
        28 to "METER_GUIDE_DIRECTION_2BRANCH_RIGHT",
        30 to "METER_GUIDE_DIRECTION_LEFT_BACK_1",
        31 to "METER_GUIDE_DIRECTION_LEFT_BACK_2",
        32 to "METER_GUIDE_DIRECTION_LEFT_SIDE_2BRANCH_LEFT",
        33 to "METER_GUIDE_DIRECTION_LEFT_SIDE_2BRANCH_RIGHT",
        34 to "METER_GUIDE_DIRECTION_LEFT_SIDE_3BRANCH_LEFT",
        35 to "METER_GUIDE_DIRECTION_LEFT_SIDE_3BRANCH_MIDDLE",
        36 to "METER_GUIDE_DIRECTION_LEFT_SIDE_3BRANCH_RIGHT",
        37 to "METER_GUIDE_DIRECTION_LEFT_FRONT_2",
        38 to "METER_GUIDE_DIRECTION_LEFT_FRONT_3",
        40 to "METER_GUIDE_DIRECTION_RIGHT_BACK_1",
        41 to "METER_GUIDE_DIRECTION_RIGHT_BACK_2",
        42 to "METER_GUIDE_DIRECTION_RIGHT_SIDE_2BRANCH_LEFT",
        43 to "METER_GUIDE_DIRECTION_RIGHT_SIDE_2BRANCH_RIGHT",
        44 to "METER_GUIDE_DIRECTION_RIGHT_SIDE_3BRANCH_LEFT",
        45 to "METER_GUIDE_DIRECTION_RIGHT_SIDE_3BRANCH_MIDDLE",
        46 to "METER_GUIDE_DIRECTION_RIGHT_SIDE_3BRANCH_RIGHT",
        47 to "METER_GUIDE_DIRECTION_RIGHT_FRONT_2",
        48 to "METER_GUIDE_DIRECTION_RIGHT_FRONT_3",
        51 to "METER_GUIDE_DIRECTION_ISLAND_IN_1",
        52 to "METER_GUIDE_DIRECTION_ISLAND_IN_2",
        53 to "METER_GUIDE_DIRECTION_ISLAND_IN_3",
        54 to "METER_GUIDE_DIRECTION_ISLAND_IN_4",
        55 to "METER_GUIDE_DIRECTION_ISLAND_IN_5",
        56 to "METER_GUIDE_DIRECTION_ISLAND_IN_6",
        57 to "METER_GUIDE_DIRECTION_ISLAND_IN_7",
        58 to "METER_GUIDE_DIRECTION_ISLAND_IN_8",
        59 to "METER_GUIDE_DIRECTION_ISLAND_IN_9",
        60 to "METER_GUIDE_DIRECTION_DEST_1",
        61 to "METER_GUIDE_DIRECTION_DEST_2",
        62 to "METER_GUIDE_DIRECTION_DEST_3",
        63 to "METER_GUIDE_DIRECTION_VIA",
        64 to "METER_GUIDE_DIRECTION_TUNNEL_1",
        65 to "METER_GUIDE_DIRECTION_TUNNEL_2",
        66 to "METER_GUIDE_DIRECTION_TOLLGATE",
        81 to "METER_GUIDE_DIRECTION_LEFT_SIDE_STRAIGHT",
        82 to "METER_GUIDE_DIRECTION_RIGHT_SIDE_STRAIGHT",
        83 to "METER_GUIDE_DIRECTION_3BRANCH_LEFT_STRAIGHT",
        84 to "METER_GUIDE_DIRECTION_3BRANCH_RIGHT_STRAIGHT",
        85 to "METER_GUIDE_DIRECTION_BACK_LEFT",
        86 to "METER_GUIDE_DIRECTION_BACK_RIGHT",
        87 to "METER_GUIDE_DIRECTION_RIGHT_BACK",
        88 to "METER_GUIDE_DIRECTION_RIGHT_BACK_LEFT",
        89 to "METER_GUIDE_DIRECTION_RIGHT_BACK_RIGHT",
        90 to "METER_GUIDE_DIRECTION_DIRECT",
        1000 to "METER_GUIDE_DIRECTION_INVALID_AUTONAVI",
        1001 to "METER_GUIDE_DIRECTION_VEHICLE_AUTONAVI",
        1002 to "METER_GUIDE_DIRECTION_LEFT_AUTONAVI",
        1003 to "METER_GUIDE_DIRECTION_RIGHT_AUTONAVI",
        1004 to "METER_GUIDE_DIRECTION_LEFT_FRONT_AUTONAVI",
        1005 to "METER_GUIDE_DIRECTION_RIGHT_FRONT_AUTONAVI",
        1006 to "METER_GUIDE_DIRECTION_LEFT_BACK_AUTONAVI",
        1007 to "METER_GUIDE_DIRECTION_RIGHT_BACK_AUTONAVI",
        1008 to "METER_GUIDE_DIRECTION_LEFT_UTURN_AUTONAVI",
        1009 to "METER_GUIDE_DIRECTION_FRONT_AUTONAVI",
        1010 to "METER_GUIDE_DIRECTION_VIA_AUTONAVI",
        1011 to "METER_GUIDE_DIRECTION_ISLAND_IN_AUTONAVI",
        1012 to "METER_GUIDE_DIRECTION_ISLAND_OUT_AUTONAVI",
        1013 to "METER_GUIDE_DIRECTION_SAPA_AUTONAVI",
        1014 to "METER_GUIDE_DIRECTION_TOLLGATE_AUTONAVI",
        1015 to "METER_GUIDE_DIRECTION_DEST_AUTONAVI",
        1016 to "METER_GUIDE_DIRECTION_TUNNEL_AUTONAVI",
        1017 to "METER_GUIDE_DIRECTION_ISLAND_IN_REV_AUTONAVI",
        1018 to "METER_GUIDE_DIRECTION_ISLAND_OUT_REV_AUTONAVI",
        1019 to "METER_GUIDE_DIRECTION_RIGHT_UTURN_AUTONAVI",
        1020 to "METER_GUIDE_DIRECTION_DIRECT_AUTONAVI",
        1021 to "METER_GUIDE_DIRECTION_ISLAND_CROSS_LEFT_AUTONAVI",
        1022 to "METER_GUIDE_DIRECTION_ISLAND_CROSS_RIGHT_AUTONAVI",
        1023 to "METER_GUIDE_DIRECTION_ISLAND_CROSS_FRONT_AUTONAVI",
        1024 to "METER_GUIDE_DIRECTION_ISLAND_CROSS_BACK_AUTONAVI",
        1025 to "METER_GUIDE_DIRECTION_ISLAND_CROSS_LEFT_REV_AUTONAVI",
        1026 to "METER_GUIDE_DIRECTION_ISLAND_CROSS_RIGHT_REV_AUTONAVI",
        1027 to "METER_GUIDE_DIRECTION_ISLAND_CROSS_FRONT_REV_AUTONAVI",
        1028 to "METER_GUIDE_DIRECTION_ISLAND_CROSS_BACK_REV_AUTONAVI",
    )
}
