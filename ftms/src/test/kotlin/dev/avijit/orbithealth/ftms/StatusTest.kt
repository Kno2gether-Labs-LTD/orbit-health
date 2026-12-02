package dev.avijit.orbithealth.ftms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusTest {
    @Test fun trainingStatusPhases() {
        assertEquals(BeltPhase.IDLE, TrainingStatus.parse("0001".hexBytes())!!.phase)
        assertEquals(BeltPhase.RUNNING, TrainingStatus.parse("000d".hexBytes())!!.phase)
        assertEquals(BeltPhase.COUNTDOWN, TrainingStatus.parse("000e".hexBytes())!!.phase)
        assertEquals(BeltPhase.POST_WORKOUT, TrainingStatus.parse("000f".hexBytes())!!.phase)
        assertEquals(BeltPhase.PAUSING, TrainingStatus.parse("0010".hexBytes())!!.phase)
        assertEquals(BeltPhase.PAUSED, TrainingStatus.parse("0011".hexBytes())!!.phase)
        // Standard interval states also mean the belt is moving.
        assertEquals(BeltPhase.RUNNING, TrainingStatus.parse("0002".hexBytes())!!.phase)
        assertEquals(BeltPhase.RUNNING, TrainingStatus.parse("000b".hexBytes())!!.phase)
        assertEquals(BeltPhase.OTHER, TrainingStatus.parse("0000".hexBytes())!!.phase)
        assertEquals(BeltPhase.OTHER, TrainingStatus.parse("0042".hexBytes())!!.phase)
        assertEquals(0x0e, TrainingStatus.parse("000e".hexBytes())!!.code)
    }

    @Test fun trainingStatusStringIsKept() {
        val s = TrainingStatus.parse(byteArrayOf(0x01, 0x0d) + "Walk".toByteArray())!!
        assertEquals("Walk", s.text)
        assertNull(TrainingStatus.parse(byteArrayOf(0x00)))
    }

    @Test fun machineStatusOpsFromTheLiveTest() {
        assertEquals(MachineStatus.Started, MachineStatus.parse("0400".hexBytes()))
        assertEquals(MachineStatus.Stopped, MachineStatus.parse("0201".hexBytes()))
        assertEquals(MachineStatus.Paused, MachineStatus.parse("0202".hexBytes()))
        assertEquals(MachineStatus.TargetSpeed(1.0), MachineStatus.parse("056400".hexBytes()))
        assertEquals(MachineStatus.TargetSpeed(1.5), MachineStatus.parse("059600".hexBytes()))
        assertEquals(MachineStatus.TargetSpeed(0.0), MachineStatus.parse("050000".hexBytes()))
    }

    @Test fun machineStatusOtherOps() {
        assertEquals(MachineStatus.Reset, MachineStatus.parse("01".hexBytes()))
        assertEquals(MachineStatus.SafetyKey, MachineStatus.parse("03".hexBytes()))
        assertTrue(MachineStatus.SafetyKey.isSafetyStop)
        assertFalse(MachineStatus.Stopped.isSafetyStop)
        assertEquals(MachineStatus.TargetIncline(-2.5), MachineStatus.parse("06e7ff".hexBytes()))
        assertEquals(MachineStatus.ControlLost, MachineStatus.parse("ff".hexBytes()))
        assertEquals(MachineStatus.Other(0x0a, "1234"), MachineStatus.parse("0a1234".hexBytes()))
        assertNull(MachineStatus.parse(ByteArray(0)))
        // A target speed with no value is not a target.
        assertEquals(MachineStatus.Other(0x05, ""), MachineStatus.parse("05".hexBytes()))
    }

    @Test fun controlResponsesFromTheLiveTest() {
        val ok = ControlResponse.parse("800001".hexBytes())!!
        assertEquals(FtmsOp.REQUEST_CONTROL, ok.requestOp)
        assertEquals(ResultCode.SUCCESS, ok.result)
        assertTrue(ok.ok)
        assertEquals(ResultCode.SUCCESS, ControlResponse.parse("800701".hexBytes())!!.result)
        assertEquals(FtmsOp.SET_TARGET_SPEED, ControlResponse.parse("800201".hexBytes())!!.requestOp)
        assertEquals(FtmsOp.STOP_OR_PAUSE, ControlResponse.parse("800801".hexBytes())!!.requestOp)
    }

    @Test fun controlResponseErrors() {
        assertEquals(ResultCode.NOT_SUPPORTED, ControlResponse.parse("800202".hexBytes())!!.result)
        assertEquals(ResultCode.INVALID_PARAMETER, ControlResponse.parse("800203".hexBytes())!!.result)
        assertEquals(ResultCode.FAILED, ControlResponse.parse("800204".hexBytes())!!.result)
        val denied = ControlResponse.parse("800705".hexBytes())!!
        assertEquals(ResultCode.CONTROL_NOT_PERMITTED, denied.result)
        assertFalse(denied.ok)
        assertEquals(ResultCode.UNKNOWN, ControlResponse.parse("800799".hexBytes())!!.result)
        assertNull(ControlResponse.parse("0001".hexBytes()))
        assertNull(ControlResponse.parse("8000".hexBytes()))
    }

    @Test fun vendorErrorCodes() {
        assertTrue(VendorError.parse("07".hexBytes())!!.safetyKey)
        assertTrue(VendorError.parse("0700".hexBytes())!!.safetyKey)
        assertTrue(VendorError.parse("07000000".hexBytes())!!.safetyKey)
        val hot = VendorError.parse("0f00".hexBytes())!!
        assertEquals(15, hot.code)
        assertTrue(hot.overheating)
        assertTrue(hot.isError)
        assertFalse(VendorError.parse("00".hexBytes())!!.isError)
        assertEquals(0x0102, VendorError.parse("0201".hexBytes())!!.code)
        assertNull(VendorError.parse(ByteArray(0)))
    }

    @Test fun everyStatusFrameInTheReplayParses() {
        for (e in Replay.load()) when (e.uuid) {
            "2ad3" -> assertTrue(e.hex, TrainingStatus.parse(e.bytes)!!.phase != BeltPhase.OTHER)
            "2ada" -> assertFalse(e.hex, MachineStatus.parse(e.bytes) is MachineStatus.Other)
            "2ad9" -> if (e.kind == "notify") assertTrue(e.hex, ControlResponse.parse(e.bytes)!!.ok)
        }
    }
}
