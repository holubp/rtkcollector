package org.rtkcollector.app.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import org.rtkcollector.app.alarms.*
import org.rtkcollector.app.BuildConfig
import org.rtkcollector.app.base.BasePositionJsonCodec
import org.rtkcollector.app.diagnostics.DiagnosticCategory
import org.rtkcollector.app.diagnostics.failureDiagnosticAttributes
import org.rtkcollector.app.diagnostics.writerIssueDiagnosticAttributes
import org.rtkcollector.app.diagnostics.failureCleanupIssues
import org.rtkcollector.app.diagnostics.ProcessDiagnosticIdentity
import org.rtkcollector.app.diagnostics.DiagnosticsSettings
import org.rtkcollector.app.diagnostics.DiagnosticsStore
import org.rtkcollector.app.diagnostics.PerformanceDiagnosticSample
import org.rtkcollector.app.diagnostics.PerformanceDiagnostics
import org.rtkcollector.app.diagnostics.RuntimeDiagnosticRecord
import org.rtkcollector.app.diagnostics.RecoveryEvidenceOwner
import org.rtkcollector.app.diagnostics.RecoveryCueEvidence
import org.rtkcollector.app.diagnostics.RecoveryStage
import org.rtkcollector.app.diagnostics.RecoveryTimeline
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnosticOwner
import org.rtkcollector.app.diagnostics.operatorFailureCause
import org.rtkcollector.app.diagnostics.reportOperatorDecision
import org.rtkcollector.app.diagnostics.RuntimeDiagnostics
import org.rtkcollector.app.diagnostics.DiagnosticLevel
import org.rtkcollector.app.diagnostics.SessionDiagnostics
import org.rtkcollector.app.diagnostics.redactDiagnosticText
import org.rtkcollector.app.mocklocation.MockFixFeed
import org.rtkcollector.app.mocklocation.MockDeviceTime
import org.rtkcollector.app.mocklocation.MockGpsController
import org.rtkcollector.app.mocklocation.MockGpsPhase
import org.rtkcollector.app.mocklocation.MockGpsIssue
import org.rtkcollector.app.mocklocation.MockGpsRequest
import org.rtkcollector.app.mocklocation.MockGpsStatus
import org.rtkcollector.app.mocklocation.MockRoverEpochs
import org.rtkcollector.app.profile.CasterDialSnapshot
import org.rtkcollector.app.permissions.batteryOptimisationExemption
import org.rtkcollector.app.permissions.batteryRestrictionEvidence
import org.rtkcollector.app.profile.ProfileStores
import org.rtkcollector.app.profile.ObservedStationBands
import org.rtkcollector.app.profile.StationBandOwner
import org.rtkcollector.app.profile.StationBandStream
import org.rtkcollector.app.mocklocation.ProcessMockGps
import org.rtkcollector.app.profile.RecordingPolicyProfile
import org.rtkcollector.app.profile.ExportStorage
import org.rtkcollector.app.profile.ActiveSetupOptionKey
import org.rtkcollector.app.profile.SatelliteTelemetryCapability
import org.rtkcollector.app.profile.ntripSecurityPolicy
import org.rtkcollector.app.profile.storageValue
import org.rtkcollector.app.profile.validateUm980OutputFrequenciesForStart
import org.rtkcollector.app.profile.validateWorkflowModeCommandsForStart
import org.rtkcollector.app.receiver.isPlausibleUm980MaintenanceResponse
import org.rtkcollector.app.receiver.Um980SaveReplyFraming
import org.rtkcollector.app.receiver.isUm980SaveConfigOkResponse
import org.rtkcollector.app.receiver.um980VersionProbeBytes
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import org.rtkcollector.app.sessions.SessionWriterLease
import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.core.session.ObservationStorage
import org.rtkcollector.core.session.SessionFilePlan
import org.rtkcollector.core.session.CorrectionInputIntegrity
import org.rtkcollector.app.ui.usb.UsbStartAccessDecision
import org.rtkcollector.app.usb.AndroidUsbSerialTransport
import org.rtkcollector.app.usb.RecordingUsbMismatchException
import org.rtkcollector.app.usb.RecordingUsbOpenPolicy
import org.rtkcollector.app.usb.UsbSerialOpenOptions
import org.rtkcollector.core.capture.AdvisoryConsumer
import org.rtkcollector.core.capture.AdvisoryReadContext
import org.rtkcollector.core.capture.RoverAdmission
import org.rtkcollector.core.capture.RxAdmission
import org.rtkcollector.core.capture.RxRecoveryBoundary
import org.rtkcollector.core.capture.AsyncAdvisoryFanout
import org.rtkcollector.core.capture.AdvisoryFanout
import org.rtkcollector.core.capture.CaptureEvent
import org.rtkcollector.core.capture.CaptureEventSink
import org.rtkcollector.core.capture.CaptureRuntime
import org.rtkcollector.core.capture.CaptureFailureDisposition
import org.rtkcollector.core.capture.RawRecorder
import org.rtkcollector.core.capture.RawRecordingFlushPolicy
import org.rtkcollector.core.capture.RawRecordingStorageException
import org.rtkcollector.core.capture.captureFailureDisposition
import org.rtkcollector.core.capture.RecordingHealthEvent
import org.rtkcollector.core.capture.RecordingHealthMonitor
import org.rtkcollector.core.correction.DefaultNtripRuntimeClient
import org.rtkcollector.core.correction.NtripClient
import org.rtkcollector.core.correction.JavaNtripSocketConnector
import org.rtkcollector.core.correction.NtripSocketConnector
import org.rtkcollector.core.correction.NtripCasterUploadController
import org.rtkcollector.core.correction.NtripCasterUploadPolicy
import org.rtkcollector.core.correction.NtripCasterUploadRequest
import org.rtkcollector.core.correction.NtripCasterUploadRetryMode as CoreCasterUploadRetryMode
import org.rtkcollector.core.correction.NtripCasterUploadRetryPolicy
import org.rtkcollector.core.correction.NtripCasterUploadRuntimeConfig
import org.rtkcollector.core.correction.NtripCasterUploadSafetyPolicy
import org.rtkcollector.core.correction.NtripCasterUploadSnapshot
import org.rtkcollector.core.correction.NtripCredentials
import org.rtkcollector.core.correction.NtripProtocolVersion
import org.rtkcollector.core.correction.NtripReconnectPolicy
import org.rtkcollector.core.correction.NtripRequest
import org.rtkcollector.core.correction.NtripRuntimeConfig
import org.rtkcollector.core.correction.NtripRuntimeController
import org.rtkcollector.core.correction.NtripRuntimeSnapshot
import org.rtkcollector.core.correction.NtripRuntimeState
import org.rtkcollector.core.correction.NtripFailureKind
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.correction.RoverEpoch
import org.rtkcollector.core.correction.NtripConnectionState
import org.rtkcollector.core.correction.CorrectionProbe
import org.rtkcollector.core.correction.correctionObservationTime
import org.rtkcollector.core.correction.Rtcm3Frame
import org.rtkcollector.core.correction.Rtcm3MsmParser
import org.rtkcollector.core.correction.Rtcm3ReferenceStation
import org.rtkcollector.core.correction.Rtcm3ReferenceStationParser
import org.rtkcollector.core.correction.Rtcm3MsmSignal
import org.rtkcollector.core.correction.SatelliteConstellation as RtcmSatelliteConstellation
import org.rtkcollector.core.quality.SatelliteConstellation as MonitorSatelliteConstellation
import org.rtkcollector.core.quality.SatelliteMonitorEngine
import org.rtkcollector.core.quality.SatelliteMonitorInputBatch
import org.rtkcollector.core.quality.SatelliteMonitorSource
import org.rtkcollector.core.quality.SatelliteSignalKey
import org.rtkcollector.core.quality.SatelliteSignalObservation
import org.rtkcollector.core.rtklib.RtklibConfig
import org.rtkcollector.core.rtklib.RtklibBackendFactory
import org.rtkcollector.core.rtklib.RtklibEngineSnapshot
import org.rtkcollector.core.rtklib.RtklibEngineState
import org.rtkcollector.core.rtklib.RtklibInputChunk
import org.rtkcollector.core.rtklib.RtklibInputStreamKind
import org.rtkcollector.core.rtklib.RtklibNativeBridge
import org.rtkcollector.core.rtklib.RtklibOutputWriters
import org.rtkcollector.core.rtklib.RtklibPreset
import org.rtkcollector.core.rtklib.RtklibSatelliteUsage
import org.rtkcollector.core.rtklib.RtklibSolutionReceipt
import org.rtkcollector.core.solution.SolutionEngine
import org.rtkcollector.core.rtklib.RtklibWorker
import org.rtkcollector.core.session.AntennaMetadata
import org.rtkcollector.core.session.NtripSessionMetadata
import org.rtkcollector.core.session.SerialParameters
import org.rtkcollector.core.session.SessionWriterCloseReport
import org.rtkcollector.core.session.SessionWriterOpenException
import org.rtkcollector.core.session.SessionWriterIssue
import org.rtkcollector.core.session.SessionWriterIssueCategory
import org.rtkcollector.core.session.SessionWriterIssueSeverity
import org.rtkcollector.core.session.SessionMetadata
import org.rtkcollector.core.session.SessionMode
import org.rtkcollector.core.session.exportSessionMetadata
import org.rtkcollector.receiver.unicore.NmeaSentenceExtractor
import org.rtkcollector.receiver.unicore.NmeaGgaFix
import org.rtkcollector.receiver.unicore.NmeaGgaParser
import org.rtkcollector.receiver.unicore.NmeaGsaParser
import org.rtkcollector.receiver.unicore.NmeaGstParser
import org.rtkcollector.receiver.unicore.NmeaGsvParser
import org.rtkcollector.receiver.unicore.NmeaSatelliteMonitorMapper
import org.rtkcollector.receiver.unicore.Um980AsciiSolution
import org.rtkcollector.receiver.unicore.Um980AsciiSolutionParser
import org.rtkcollector.receiver.unicore.Um980BinaryParser
import org.rtkcollector.receiver.unicore.Um980MessageFrequencyTracker
import org.rtkcollector.receiver.unicore.Um980MessageKind
import org.rtkcollector.receiver.unicore.Um980ModeParser
import org.rtkcollector.receiver.unicore.Um980NmeaExporter
import org.rtkcollector.receiver.unicore.Um980NmeaExportOptions
import org.rtkcollector.receiver.unicore.Um980ObsvmaParser
import org.rtkcollector.receiver.unicore.Um980PersistentBaudPlan
import org.rtkcollector.receiver.unicore.Um980PersistentBaudStep
import org.rtkcollector.receiver.unicore.Um980RuntimeCommandValidator
import org.rtkcollector.receiver.unicore.Um980Telemetry
import org.rtkcollector.receiver.unicore.pppStatusLabel
import org.rtkcollector.receiver.unicore.toBestnavCandidate
import org.rtkcollector.receiver.unicore.toCandidate
import org.rtkcollector.receiver.unicore.toPppCandidate
import org.rtkcollector.receiver.unicore.um980PppStatusLabel
import org.rtkcollector.receiver.api.ReceiverCommand
import org.rtkcollector.receiver.ublox.UbloxMessageFrequencyTracker
import org.rtkcollector.receiver.ublox.UbloxMessageKind
import org.rtkcollector.receiver.ublox.UbloxNavDopParser
import org.rtkcollector.receiver.ublox.UbloxNavPvtParser
import org.rtkcollector.receiver.ublox.UbloxNavSatParser
import org.rtkcollector.receiver.ublox.UbloxNmeaExporter
import org.rtkcollector.receiver.ublox.UbloxRawxParser
import org.rtkcollector.receiver.ublox.UbloxScriptCompiler
import org.rtkcollector.receiver.ublox.UbloxTelemetry
import org.rtkcollector.core.solution.BestSolutionSelector
import org.rtkcollector.core.solution.FixClass
import org.rtkcollector.core.solution.CoordinateAverageAddResult
import org.rtkcollector.core.solution.CoordinateAverageSummary
import org.rtkcollector.core.solution.SolutionCandidate
import org.rtkcollector.core.solution.SolutionSourcePolicy
import org.rtkcollector.core.workflow.CorrectionFormat
import org.rtkcollector.core.workflow.RtklibCorrectionInputRoute
import org.rtkcollector.core.workflow.RtklibInputRoute
import org.rtkcollector.core.workflow.RtklibInputRouteKind
import org.rtkcollector.core.workflow.RtklibInputRoutePlan
import org.rtkcollector.core.workflow.RtklibRoverInputFormat
import org.rtkcollector.core.workflow.RtklibSolutionDirection
import org.rtkcollector.app.receiver.awaitUm980Reply
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal fun <T> withValidatedServiceNtripPolicy(
    host: String,
    port: Int,
    transportMode: String?,
    tlsVerification: String?,
    unsafeTlsAcknowledged: Boolean?,
    allowInsecure: Boolean,
    construct: (org.rtkcollector.core.correction.NtripEndpointSecurityPolicy) -> T,
): T {
    require(transportMode != null && tlsVerification != null && unsafeTlsAcknowledged != null) {
        "NTRIP security extras are required."
    }
    val transport = when (transportMode) {
        "TLS" -> org.rtkcollector.core.correction.NtripTransportMode.TLS
        "PLAINTEXT" -> org.rtkcollector.core.correction.NtripTransportMode.PLAINTEXT
        else -> throw IllegalArgumentException("NTRIP transport mode is invalid.")
    }
    val verification = when (tlsVerification) {
        "SYSTEM_TRUST" -> org.rtkcollector.core.correction.NtripTlsVerification.SystemTrust
        "UNSAFE" -> org.rtkcollector.core.correction.NtripTlsVerification.Unsafe
        else -> throw IllegalArgumentException("NTRIP TLS verification is invalid.")
    }
    return construct(ntripSecurityPolicy(host, port, transport, verification, unsafeTlsAcknowledged, allowInsecure))
}

internal data class ServiceNtripIntentKeys(
    val host: String,
    val port: String,
    val mountpoint: String,
    val transportMode: String,
    val tlsVerification: String,
    val unsafeTlsAcknowledged: String,
)

internal val CORRECTION_NTRIP_INTENT_KEYS = ServiceNtripIntentKeys(
    RecordingForegroundService.EXTRA_NTRIP_HOST,
    RecordingForegroundService.EXTRA_NTRIP_PORT,
    RecordingForegroundService.EXTRA_NTRIP_MOUNTPOINT,
    RecordingForegroundService.EXTRA_NTRIP_TRANSPORT_MODE,
    RecordingForegroundService.EXTRA_NTRIP_TLS_VERIFICATION,
    RecordingForegroundService.EXTRA_NTRIP_UNSAFE_TLS_ACKNOWLEDGED,
)

internal val UPLOAD_NTRIP_INTENT_KEYS = ServiceNtripIntentKeys(
    RecordingForegroundService.EXTRA_BASE_CASTER_UPLOAD_HOST,
    RecordingForegroundService.EXTRA_BASE_CASTER_UPLOAD_PORT,
    RecordingForegroundService.EXTRA_BASE_CASTER_UPLOAD_MOUNTPOINT,
    RecordingForegroundService.EXTRA_BASE_CASTER_UPLOAD_TRANSPORT_MODE,
    RecordingForegroundService.EXTRA_BASE_CASTER_UPLOAD_TLS_VERIFICATION,
    RecordingForegroundService.EXTRA_BASE_CASTER_UPLOAD_UNSAFE_TLS_ACKNOWLEDGED,
)

internal fun correctionProtocolVersion(policy: String): NtripProtocolVersion = when (policy) {
    "NTRIP_V1_ONLY" -> NtripProtocolVersion.NTRIP_V1
    "NTRIP_V2_ONLY", "NTRIP_V2_PREFERRED_WITH_COMPATIBILITY", "AUTO" -> NtripProtocolVersion.NTRIP_V2
    else -> throw IllegalArgumentException("NTRIP correction protocol policy is invalid.")
}

@Suppress("DEPRECATION")
internal fun <T> withValidatedServiceNtripIntent(
    intent: Intent,
    keys: ServiceNtripIntentKeys,
    allowInsecure: Boolean,
    construct: (org.rtkcollector.core.correction.NtripEndpointSecurityPolicy, String) -> T,
): T {
    fun requiredString(key: String): String {
        val value = intent.extras?.get(key)
        require(value is String && value.isNotBlank()) { "NTRIP $key must be a non-empty string." }
        return value
    }
    val host = requiredString(keys.host)
    val mountpoint = requiredString(keys.mountpoint)
    val port = intent.extras?.get(keys.port)
    require(port is Int && port in 1..65535) { "NTRIP port must be an integer between 1 and 65535." }
    val transportMode = requiredString(keys.transportMode)
    val tlsVerification = requiredString(keys.tlsVerification)
    val acknowledgement = intent.extras?.get(keys.unsafeTlsAcknowledged)
    require(acknowledgement is Boolean) { "NTRIP unsafe TLS acknowledgement must be a boolean." }
    return withValidatedServiceNtripPolicy(
        host, port, transportMode, tlsVerification, acknowledgement, allowInsecure,
    ) { policy -> construct(policy, mountpoint) }
}

internal fun correctionNtripRequestFromIntent(intent: Intent, allowInsecure: Boolean): NtripRequest =
    withValidatedServiceNtripIntent(intent, CORRECTION_NTRIP_INTENT_KEYS, allowInsecure) { policy, mountpoint ->
        NtripRequest(
            policy = policy,
            mountpoint = mountpoint,
            protocolVersion = correctionProtocolVersion(
                intent.getStringExtra(RecordingForegroundService.EXTRA_NTRIP_PROTOCOL_POLICY)
                    ?: "NTRIP_V2_PREFERRED_WITH_COMPATIBILITY",
            ),
            credentials = intent.getStringExtra(RecordingForegroundService.EXTRA_NTRIP_USERNAME)
                ?.takeIf { it.isNotBlank() }
                ?.let { username ->
                    NtripCredentials(
                        username = username,
                        password = intent.getStringExtra(RecordingForegroundService.EXTRA_NTRIP_PASSWORD).orEmpty(),
                    )
                },
        )
    }

@Suppress("DEPRECATION")
internal fun uploadNtripRequestFromIntent(intent: Intent, allowInsecure: Boolean): NtripCasterUploadRequest =
    withValidatedServiceNtripIntent(intent, UPLOAD_NTRIP_INTENT_KEYS, allowInsecure) { policy, mountpoint ->
        val username = intent.getStringExtra(RecordingForegroundService.EXTRA_BASE_CASTER_UPLOAD_USERNAME).orEmpty()
        val password = intent.getStringExtra(RecordingForegroundService.EXTRA_BASE_CASTER_UPLOAD_PASSWORD).orEmpty()
        val protocolPolicy = intent.extras?.get(RecordingForegroundService.EXTRA_BASE_CASTER_UPLOAD_PROTOCOL_POLICY)
        require(protocolPolicy is String) { "NTRIP caster upload protocol policy must be a string." }
        val protocolVersion = when (protocolPolicy) {
            "NTRIP_V1_ONLY" -> NtripProtocolVersion.NTRIP_V1
            "NTRIP_V2_ONLY" -> NtripProtocolVersion.NTRIP_V2
            else -> throw IllegalArgumentException("NTRIP caster upload protocol policy is invalid.")
        }
        NtripCasterUploadRequest(
            policy = policy,
            mountpoint = mountpoint,
            credentials = if (username.isNotBlank() || password.isNotEmpty()) {
                NtripCredentials(username = username, password = password)
            } else {
                null
            },
            protocolVersion = protocolVersion,
        )
    }

internal fun routeBaseCasterUploadFrame(
    frame: Rtcm3Frame,
    uploaderActive: Boolean,
    appendDroppedEvent: (Rtcm3Frame) -> Unit,
    enqueueAuditedUpload: (ByteArray, Int?) -> Boolean,
): Boolean? {
    if (!uploaderActive) return null
    if (frame.crcValid != true) {
        appendDroppedEvent(frame)
        return false
    }
    return enqueueAuditedUpload(frame.bytes, frame.messageType)
}

/** Advisory-worker proof of contiguous, already-recorded receiver bytes. */
internal class ReceiverRawFrameRange {
    private var contiguousStart = -1L
    private var lastReadStart = -1L
    private var lastReadEnd = -1L
    private var usbGeneration = -1L

    fun observe(read: AdvisoryReadContext) {
        val admission = read.admission
        if (admission == null || read.byteCount <= 0 || admission.rxStart < 0 ||
            admission.rxEnd <= admission.rxStart || admission.rxEnd - admission.rxStart != read.byteCount.toLong()) {
            lastReadStart = -1L
            lastReadEnd = -1L
            return
        }
        if (read.gapBefore || lastReadEnd != admission.rxStart || usbGeneration != admission.usbGeneration) {
            contiguousStart = admission.rxStart
        }
        lastReadStart = admission.rxStart
        lastReadEnd = admission.rxEnd
        usbGeneration = admission.usbGeneration
    }

    fun offset(startInInput: Int, frameBytes: Int): Long? {
        if (lastReadStart < 0 || frameBytes <= 0 || startInInput.toLong() >= lastReadEnd - lastReadStart) return null
        val start = lastReadStart + startInInput
        return start.takeIf { it >= contiguousStart && frameBytes.toLong() <= lastReadEnd - it }
    }
}

class RecordingForegroundService : Service(), AlarmForegroundHost {
    private enum class CompilePhase { START, STOP }
    private enum class NtripReplacementAttempt { STARTED, DEFERRED, STALE }
    private val running = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)
    private val shutdownSent = AtomicBoolean(false)
    private var shutdownWaitMillis = 10_000L
    private val ntripReconnectRequested = AtomicBoolean(false)
    private val startupOwner = RecordingStartupOwner()
    private var receiverConnectionLease: java.io.Closeable? = null
    @Volatile private var retainedStorageFailureReport = SessionWriterCloseReport()
    private val earlyRawCloseFailure = AtomicBoolean(false)
    @Volatile private var sessionCancellation = RecordingCancellation()
    private val captureThreadLock = Any()
    private val ntripOperationLock = Any()
    private val ntripReconnectThreadLock = Any()
    @Volatile private var captureThread: Thread? = null
    @Volatile private var startupReceiverAdmitted = false
    @Volatile private var startupPublication: (RecordingServiceState.() -> RecordingServiceState)? = null
    @Volatile private var startupContinuation: (() -> Unit)? = null
    private val rawReaderOwnsStorage = AtomicBoolean(false)
    @Volatile private var ntripReconnectThread: Thread? = null
    private var activeSessionLocation: String? = null
    @Volatile private var runtime: CaptureRuntime? = null
    @Volatile private var transport: AndroidUsbSerialTransport? = null
    @Volatile private var reconnectTransport: AndroidUsbSerialTransport? = null
    @Volatile private var provisionalUsbRx: CaptureRuntime? = null
    @Volatile private var provisionalRead: ReceiverAdvisoryRead? = null
    private val receiverVerifier = java.util.concurrent.ThreadPoolExecutor(1, 1, 0,
        java.util.concurrent.TimeUnit.MILLISECONDS, java.util.concurrent.ArrayBlockingQueue(8),
        { task -> Thread(task, "rtkcollector-receiver-verifier").apply { isDaemon = true } })
    @Volatile private var receiverWatchdogThread: Thread? = null
    private val receiverWatchdog = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "rtkcollector-receiver-watchdog").apply { isDaemon = true; receiverWatchdogThread = this }
    }
    @Volatile private var receiverWatch: java.util.concurrent.ScheduledFuture<*>? = null
    private val usbReconnectLock = Any()
    @Volatile private var usbReconnectThread: Thread? = null
    private val usbReinitialization = UsbReinitializationOwner()
    private var writers: RecordingSessionWriters? = null
    @Volatile private var liveSolutionWriters: LiveSolutionWriters? = null
    @Volatile private var solutionRecordingHealth: SolutionRecordingHealth? = null
    @Volatile private var receiverSolutionFramingUnavailable = false
    private var writerLease: SessionWriterLease? = null
    private var advisoryFanout: AsyncAdvisoryFanout? = null
    @Volatile private var checkedReceiverSink: ((CheckedReceiverRead) -> Unit)? = null
    private var activeSessionMetadata: SessionMetadata? = null
    @Volatile private var activeSetupSessionId: String? = null
    @Volatile private var lastSetupReceipt: SetupBridgeReceipt? = null
    private var startedSetupState: SetupBridgeState? = null
    private var latestAcceptedSetupState: SetupBridgeState? = null
    private var activeRecorder: SessionRawRecorder? = null
    private var activeEventSink: CaptureEventSink? = null
    private var activeProfileBaud: Int = 230400
    private var activeSerialBaud: Int = 230400
    private var activeTargetBaud: Int = 230400
    private var activeBaudPlan: Um980BaudTransitionPlan? = null
    @Volatile private var activeStreamPolicy: ReceiverStreamPolicy? = null
    private var activeUsbVid: Int? = null
    private var initialUsbSiblings = emptySet<Int>()
    private var activeUsbSerial: String? = null
    private var activeUsbPid: Int? = null
    private var activeUsbOpenPolicy: RecordingUsbOpenPolicy? = null
    @Volatile private var ntripController: NtripRuntimeController? = null
    private var ntripConnector: NtripSocketConnector = JavaNtripSocketConnector()
    @Volatile private var activeNtripRuntimeConfig: NtripRuntimeConfig? = null
    // Receiver byte-state updates must not overwrite the handover coordinator's display.
    private val ntripHandover = AtomicReference(CorrectionHandoverPresentation())
    internal fun correctionHandoverPresentation() = ntripHandover.get()
    @Volatile private var activeCasterUploadSecurityPolicy: org.rtkcollector.core.correction.NtripEndpointSecurityPolicy? = null
    @Volatile private var casterUploadController: NtripCasterUploadController? = null
    @Volatile private var startupUploadAdmitted = false
    private data class BoundUploadAlarm(val generation: Long, val controller: NtripCasterUploadController,
        val evidence: UploadTransferAlarmEvidence)
    @Volatile private var boundUploadAlarm: BoundUploadAlarm? = null
    @Volatile private var rtklibWorker: RtklibWorker? = null
    private data class CorrectionSolver(
        val generation: Long,
        val worker: RtklibWorker,
        val publishCommittedSnapshot: () -> Unit,
        val observeIndexedRover: (MockRoverEpochs.Receipt) -> Unit,
    )
    private data class StandaloneSolverObserver(val worker: RtklibWorker, val publish: (RtklibEngineSnapshot) -> Unit,
        val observeIndexedRover: (MockRoverEpochs.Receipt) -> Unit)
    @Volatile private var standaloneSolverObserver: StandaloneSolverObserver? = null
    @Volatile private var correctionSolver: CorrectionSolver? = null
    @Volatile private var correctionSolverStart: ((Long) -> Boolean)? = null
    private val correctionCommitLock = Any()
    private val rtklibPresentationLock = Any()
    private var rtklibBackendFactory: () -> RtklibBackendFactory = { RtklibNativeBridge() }
    private var activeWorkflowUsesNtrip: Boolean = false
    private var activeNtripSendToReceiver: Boolean = true
    private var activeSatelliteTelemetry: SatelliteTelemetryCapability = SatelliteTelemetryCapability.NONE
    private var activeSatelliteTelemetryObserved: Boolean = false
    private val satelliteMonitorController = SatelliteMonitorController()
    private var wakeLock: PowerManager.WakeLock? = null
    private var shutdownCommands: List<String> = emptyList()
    @Volatile private var state = RecordingServiceState()
    private val diagnosticsSettings by lazy { DiagnosticsSettings(this) }
    private val diagnosticsStore by lazy {
        val settings = diagnosticsSettings
        DiagnosticsStore(filesDir, retentionProvider = { settings.retention })
    }
    private val runtimeDiagnostics by lazy {
        RuntimeDiagnostics(diagnosticsStore, level = ::currentDiagnosticLevel) { false }
    }
    @Volatile private var sessionDiagnostics: SessionDiagnostics? = null
    private val recoveryEvidence = RecoveryEvidenceOwner()
    private data class RecoveryPlayback(
        val ticket: AlarmCueAttempt,
        val attempt: RecoveryEvidenceOwner.Attempt,
        val started: Boolean = false,
    )
    private val recoveryPlayback = java.util.concurrent.atomic.AtomicReference<RecoveryPlayback?>()
    private val recoveryTimeline = RecoveryTimeline(System::currentTimeMillis) { event ->
        if (event.generation != alarmGeneration) false else {
            val level = event.stage.diagnosticLevel
            runCatching { runtimeDiagnostics.record(event.toRecord(), level) }
            if (level == DiagnosticLevel.MINIMAL) sessionDiagnostics?.recordRecovery(event) ?: false else true
        }
    }

    private fun markRecovery(stage: RecoveryStage, at: Long = SystemClock.elapsedRealtime(),
        attempt: RecoveryEvidenceOwner.Attempt? = recoveryEvidence.current(), once: Boolean = true) {
        if (attempt != null && attempt.generation == alarmGeneration && at >= attempt.startedAt &&
            (!once || attempt.first(stage))) {
            recoveryTimeline.mark(stage, attempt.generation, attempt.number, at)
        }
    }

    private fun playbackMilestone(witness: RecoveryPlayback, stage: RecoveryStage, at: Long) {
        val ticket = witness.ticket
        recoveryTimeline.mark(stage, witness.attempt.generation, witness.attempt.number, at, ticket.attempt,
            ticket.cue.evidence(ticket.dueAt, ticket.speechPreparation))
    }

    private fun AlarmCueId.evidence(dueAt: Long, preparation: Long? = null) =
        RecoveryCueEvidence(phase, dueAt, episode.revision, preparation)

    private fun finishRecoveryPlayback(ticket: AlarmCueAttempt?, stage: RecoveryStage, at: Long) {
        while (true) {
            val witness = recoveryPlayback.get() ?: return
            if (ticket != null && witness.ticket != ticket) return
            if (recoveryPlayback.compareAndSet(witness, null)) {
                playbackMilestone(witness, stage, at)
                return
            }
        }
    }
    @Volatile private var stopContext = RecordingStopContext()
    private val essentialStopSealed = AtomicBoolean(false)
    private val diagnosticMaintenance = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "rtkcollector-diagnostic-maintenance").apply { isDaemon = true }
    }
    private var diagnosticSubscription: java.io.Closeable? = null
    private var debugTicker: java.util.concurrent.ScheduledFuture<*>? = null
    @Volatile private var observedDiagnosticLevel: DiagnosticLevel? = null
    @Volatile private var performanceMonitoringEnabled = false

    // Capture and the USB fence read snapshots only; the lifecycle/settings observer refreshes them.
    private fun currentDiagnosticLevel(): DiagnosticLevel = observedDiagnosticLevel ?: DiagnosticLevel.MINIMAL

    private fun refreshDiagnostics() {
        runCatching { refreshDiagnosticsUnchecked() }.onFailure { diagnosticsStore.noteWriteFailure() }
    }

    private fun refreshDiagnosticsUnchecked() {
        if (diagnosticMaintenance.isShutdown) return
        val selected = diagnosticsSettings.level
        performanceMonitoringEnabled = diagnosticsSettings.performanceMonitoringEnabled
        if (selected != observedDiagnosticLevel) {
            observedDiagnosticLevel = selected
            val journal = sessionDiagnostics
            if (journal != null) journal.record("logging-level-changed", selected.name, critical = true)
            else runtimeDiagnostics.requestRepeatFlush()
        }
        diagnosticMaintenance.execute {
            runCatching { diagnosticsStore.applyRetention(diagnosticsSettings.retention) }
                .onFailure { diagnosticsStore.noteWriteFailure() }
        }
        debugTicker?.cancel(false)
        debugTicker = if (selected == DiagnosticLevel.DEBUG && running.get()) {
            diagnosticMaintenance.scheduleAtFixedRate({
                runCatching {
                    val snapshot = state
                    runtimeDiagnostics.record(RuntimeDiagnosticRecord(System.currentTimeMillis(), DiagnosticCategory.SERVICE,
                        "DEBUG", "Capture counters", mapOf("receiverRxBytes" to snapshot.receiverRxBytes.toString(),
                            "txBytes" to snapshot.txToReceiverBytes.toString(),
                            "correctionBytes" to snapshot.correctionInputBytes.toString())), DiagnosticLevel.DEBUG)
                }
            }, 5, 5, java.util.concurrent.TimeUnit.SECONDS)
        } else null
    }
    private val performanceDiagnostics by lazy {
        PerformanceDiagnostics(diagnosticsStore) { performanceMonitoringEnabled }
    }
    private val persistentWriteInProgress = AtomicBoolean(false)
    private val persistentWriteThreadLock = Any()
    @Volatile private var persistentWriteThread: Thread? = null
    private val runtimeLock = Any()
    private val receiverTx = ReceiverTxOwners<CaptureRuntime>()
    private val receiverReply = java.util.concurrent.atomic.AtomicReference<ReceiverReplyTap?>()
    private val usbIdentity = UsbReconnectIdentity()
    private val usbReadFence = ReceiverReadRecoveryFence()
    private val physicalReadGenerations = java.util.concurrent.atomic.AtomicLong()
    private val usbConsent = UsbRecoveryConsent()
    private val usbRecoveryNeeded = AtomicBoolean(false)
    @Volatile private var usbRecoveryStage: String? = null
    private var usbPermissionRegistered = false
    private var usbPermissionIntent: android.app.PendingIntent? = null
    private val stopDispatcher = RecordingStopDispatcher()
    private var ntripRateWindowStartedAtMillis: Long = 0L
    private var ntripRateWindowCorrectionBytes: Long = 0L
    private var ntripRateWindowTxBytes: Long = 0L
    private var lastNotificationUpdateAtMillis: Long = 0L
    private var lastNotificationText: String = ""
    private val notificationEpoch = RecordingNotificationDelivery.nextEpoch()
    private val notificationRevision = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile private var routineNotificationDelivery: RecordingNotificationDelivery? = null
    @Volatile
    private var activeReceiverFamily: String = ""
    internal var scheduleMockObserver: (() -> Unit) -> AutoCloseable = ::launchMockObserver
    private var mockObserver: AutoCloseable? = null
    private var mockGps: MockGpsController? = null
    private val mockAdmissionLock = Any()
    @Volatile private var mockSession: RecordingMockSession? = null
    @Volatile private var receiverRead: ReceiverAdvisoryRead? = null
    @Volatile private var cachedMockStatus = ScopedMockGpsStatus()
    private var screenSolutionPolicy: SolutionSourcePolicy = SolutionSourcePolicy.AUTO_BEST
    // Primary receiver timestamps use wall time; mock eligibility uses a separate read clock.
    private var deviceSolutionWallClock: () -> Long = System::currentTimeMillis
    @Volatile private var ubloxFrequencyDisplay: Pair<Long, String>? = null
    @Volatile private var lastUbloxNavSat: Pair<Long, Int?>? = null
    private val routineStateBroadcastRateLimiter =
        StateBroadcastRateLimiter(ROUTINE_STATE_BROADCAST_INTERVAL_MILLIS)
    private var sharedNmeaGgaParser: NmeaGgaParser = NmeaGgaParser()
    private val solutionCandidates =
        java.util.concurrent.ConcurrentHashMap<String, org.rtkcollector.core.solution.SolutionCandidate>()
    private val receiverSolutionReceipts = java.util.concurrent.ConcurrentHashMap<String, Pair<SolutionCandidate, Long>>()

    private fun currentSolutionEvidence(wallNow: Long): List<SolutionCandidate> {
        val now = SystemClock.elapsedRealtime()
        return receiverSolutionReceipts.values.mapNotNull { (candidate, at) ->
            val age = now - at
            if (age in 0L..5_000L) candidate.copy(updatedAtMillis = wallNow - age) else null
        } + listOfNotNull(solutionCandidates["RTKLIB"])
    }
    private val coordinateAveragingController = CoordinateAveragingController()
    private val recordingHealthMonitor = RecordingHealthMonitor()

    private val alarmMain = Handler(Looper.getMainLooper())
    private val captureDashboard = CaptureDashboardDelivery(
        schedule = { alarmMain.post(it) },
        current = { captureThread.takeIf { running.get() && !alarmDestroyed } },
        publish = { publishDashboardSafely() },
    )
    private val alarmSettingsThread = java.util.concurrent.atomic.AtomicReference<Thread?>(null)
    private val alarmSettingsIo = java.util.concurrent.ThreadPoolExecutor(1, 1, 0,
        java.util.concurrent.TimeUnit.MILLISECONDS, java.util.concurrent.ArrayBlockingQueue(1),
        java.util.concurrent.ThreadFactory {
            Thread(it, "rtkcollector-alarm-settings").apply { isDaemon = true }.also(alarmSettingsThread::set)
        })
    private val alarmSettings by lazy { AlarmSettingsStore(this) }
    private var alarmSettingsSubscription: java.io.Closeable? = null
    @Volatile private var alarmEffects: AlarmEffectsRuntime? = null
    private var alarmStateBroadcaster: AlarmStateBroadcaster? = null
    private var alarmController: RecordingAlarmController? = null
    @Volatile private var alarmGeneration = -1L
    @Volatile private var alarmDeliveryDiagnosticOwner = OperatorDiagnosticOwner()
    @Volatile private var receiverHealthDiagnosticOwner = OperatorDiagnosticOwner()
    @Volatile private var positionAlarmDiagnosticOwner = OperatorDiagnosticOwner()
    private val alarmSettingsFence = AlarmSettingsFence()
    @Volatile private var alarmSettingsSnapshot = AlarmSettingsSnapshot.defaults()
    @Volatile private var alarmDestroyed = false
    private val alarmSettingsPending = java.util.concurrent.atomic.AtomicBoolean(false)
    private data class AlarmSettingsRead(val revision: Long, val result: Result<AlarmSettingsSnapshot>)
    private val pendingAlarmSettingsRead = java.util.concurrent.atomic.AtomicReference<AlarmSettingsRead?>(null)
    private val alarmReceiverLost = java.util.concurrent.atomic.AtomicBoolean(false)
    private val receiverAlarmRecovery = ReceiverAlarmRecovery(RecordingHealthMonitor.DEFAULT_RECEIVER_STALL_MILLIS)
    private val alarmProtocolLost = java.util.concurrent.atomic.AtomicBoolean(false)
    private var lastReportedReceiverFault: ReceiverFault? = null // Read fence.
    private var alarmPositionAfter = Long.MIN_VALUE // Read fence.
    private val alarmPositionSequence = java.util.concurrent.atomic.AtomicLong(0)
    private var alarmSourceSelector = AlarmSourceSelector("generic", false)
    private var alarmSolutionEvidence = AlarmSolutionEvidence()
    private var alarmRtklibEpoch = AlarmRtklibEpochTracker()
    private var downloadTransferEvidence = TransferAlarmEvidence()
    @Volatile private var downloadOperatorEvidence = TransferDiagnosticEvidence(TransferDirection.DOWNLOAD)
    @Volatile private var correctionTxDiagnostics = CorrectionTxDiagnosticEvidence()
    @Volatile private var uploadOperatorEvidence = TransferDiagnosticEvidence(TransferDirection.UPLOAD)
    private val downloadAlarmWorkerSequence = java.util.concurrent.atomic.AtomicLong()
    private var solverAlarmEvidence = SolverAlarmEvidence()
    private val solverAlarmWorkerSequence = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var alarmLastDesired = AlarmDesiredState.EMPTY
    private val alarmPlaybackDeadline = AlarmPlaybackDeadline()
    private val managedAlarmDeadline = ManagedAlarmDeadline()
    private val alarmAudioStatus get() = alarmPlaybackDeadline.status
    @Volatile private var alarmPlaybackForeground = false
    @Volatile private var alarmPlaybackMode: AlarmServiceMode? = null
    @Volatile private var alarmServiceStartId = 0
    private val alarmPresentation = AlarmPresentationStore()
    private val alarmBroadcast get() = alarmPresentation.snapshot()
    private val alarmAudibilityEvidence = AlarmAudibilityEvidence()
    private var nextAlarmEnvironmentSample = 0L // Alarm policy worker only.
    private var alarmUsbRegistered = false
    private val alarmUsbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = intent.platformUsbDevice() ?: return
            usbConsent.detached(device.deviceId)
            if (running.get() && (usbIdentity.matches(device.deviceId) || reconnectTransport?.deviceId == device.deviceId)) {
                var interruptedStart = false
                usbReadFence.detached {
                    interruptedStart = state.lifecycle == RecordingLifecycleState.STARTING && !startupReceiverAdmitted
                    retireProvisionalRead()
                    invalidateReceiverRead()
                    usbRecoveryNeeded.set(true)
                    val alreadyLost = alarmReceiverLost.getAndSet(true)
                    state = state.copy(rawRecordingActive = false)
                    raiseReceiverLossAlarm("USB receiver disconnected.", detached = !alreadyLost)
                }
                if (interruptedStart && running.get()) {
                    failRecordingStart(IllegalStateException(
                        "USB receiver disconnected during initialization. Reconnect it and start again."))
                }
            }
        }
    }

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            runCatching {
                val ticket = usbConsentTicket(intent) ?: return
                val device = intent.platformUsbDevice() ?: return
                if (device.deviceId != ticket.deviceId || !running.get()) return
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                if (!usbConsent.complete(ticket, granted)) return
                if (!granted) serviceDiagnostic(DiagnosticCode.USB_RECOVERY_PERMISSION_DENIED,
                    DiagnosticSeverity.WARNING, DiagnosticCause.PERMISSION)
            }.onFailure {
                serviceDiagnostic(DiagnosticCode.USB_RECOVERY_PERMISSION_RESULT_FAILED,
                    DiagnosticSeverity.ERROR, operatorFailureCause(it), DiagnosticLevel.VERBOSE)
            }
        }
    }

    @Synchronized private fun usbRecoveryStatus(
        stage: String,
        message: String,
        code: DiagnosticCode? = null,
        cause: DiagnosticCause = DiagnosticCause.UNKNOWN,
    ) {
        if (!running.get() || usbRecoveryStage == stage) return
        usbRecoveryStage = stage
        if (code != null) serviceDiagnostic(code, DiagnosticSeverity.WARNING, cause)
        else recordRuntimeDiagnostic(DiagnosticCategory.USB, "DEBUG", { "USB recovery stage: $stage." })
        state = state.copy(lastError = message, errorCategory = RecordingErrorCategory.USB,
            errorSeverity = RecordingErrorSeverity.DEGRADED, rawRecordingActive = false)
        queueReceiverDashboard()
    }

    private fun reportUsbRecoveryMismatch() {
        usbRecoveryStatus("incompatible-profile",
            "USB receiver/profile mismatch: native u-blox cannot use this session's UM980 commands. " +
                "Reconnect the original receiver to resume recording.",
            DiagnosticCode.USB_RECOVERY_DEVICE_MISMATCH, DiagnosticCause.INCOMPATIBLE)
    }

    private fun requestRecoveryPermission(device: UsbDevice) {
        val ticket = usbConsent.request() ?: run {
            if (usbConsent.requiresReattachForRequest()) {
                usbRecoveryStatus("permission-reattach",
                    "USB access is no longer available. Reconnect the receiver to request permission again.",
                    DiagnosticCode.USB_RECOVERY_PERMISSION_REQUIRED, DiagnosticCause.PERMISSION)
            }
            return
        }
        usbRecoveryStatus("permission-pending", "Approve USB permission to resume receiver recording.",
            DiagnosticCode.USB_RECOVERY_PERMISSION_REQUIRED, DiagnosticCause.PERMISSION)
        alarmMain.post {
            runCatching {
                if (!running.get() || !usbConsent.isCurrent(ticket)) return@post
                check(usbPermissionRegistered) { "USB permission receiver unavailable." }
                usbPermissionIntent?.cancel()
                val pending = usbConsentPendingIntent(this, ticket)
                usbPermissionIntent = pending
                if (!running.get() || !usbConsent.isCurrent(ticket)) { pending.cancel(); return@post }
                (getSystemService(USB_SERVICE) as UsbManager).requestPermission(device, pending)
            }.onFailure {
                if (usbConsent.complete(ticket, false)) serviceDiagnostic(DiagnosticCode.USB_RECOVERY_PERMISSION_REQUEST_FAILED,
                    DiagnosticSeverity.ERROR, operatorFailureCause(it), DiagnosticLevel.VERBOSE)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { createNotificationChannel() }
        routineNotificationDelivery = runCatching { RecordingNotificationRuntime.get(this) }.getOrNull()
        diagnosticSubscription = diagnosticsSettings.observeChanges { refreshDiagnostics() }
        refreshDiagnostics()
        // USB recovery is independent of optional alarm initialization.
        runCatching {
            ContextCompat.registerReceiver(this, alarmUsbReceiver, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED), ContextCompat.RECEIVER_NOT_EXPORTED)
            alarmUsbRegistered = true
            ContextCompat.registerReceiver(this, usbPermissionReceiver, usbConsentFilter(), ContextCompat.RECEIVER_NOT_EXPORTED)
            usbPermissionRegistered = true
        }.onFailure {
            serviceDiagnostic(DiagnosticCode.USB_RECOVERY_LISTENER_FAILED,
                DiagnosticSeverity.ERROR, operatorFailureCause(it), DiagnosticLevel.VERBOSE)
        }
        val broadcaster = runCatching { AlarmStateBroadcaster.get(this) }.getOrNull()
        alarmStateBroadcaster = broadcaster
        val presentation = alarmPresentation
        alarmController = RecordingAlarmController(SystemClock::elapsedRealtime,
            { desired -> alarmMain.post { handleAlarmDesired(desired) } },
            { generation ->
                alarmEffects?.invalidate(generation)
                alarmEffects?.cancelAudio(generation)
            }, onTick = ::checkAlarmPlaybackDeadline,
            onStoppedTransferRetirements = { generation, proofs ->
                presentation.rememberStoppedRetirements(generation, proofs)?.let { broadcaster?.offer(it) }
            }, onAlarmReduced = ::recordAlarmReduction)
        // Attaching the host only publishes ownership. The process runtime acquires and
        // configures each Android effect on its own lane, not here or during Stop.
        alarmEffects = runCatching { AlarmEffectsRuntime.get(this).also { it.attach(this) } }
            .onFailure { recordRuntimeDiagnostic(DiagnosticCategory.SERVICE, "ERROR",
                { "Alarm delivery initialization failed; recording remains available." }) }.getOrNull()
        refreshAlarmSettings()
        mockGps = ProcessMockGps.controllerOrNull(this)
        if (mockGps != null) {
            mockObserver = runCatching { scheduleMockObserver(::observeMockGps) }.getOrNull()
            if (mockObserver == null) mockGps = null
        }
    }

    private fun launchMockObserver(observe: () -> Unit): AutoCloseable {
        val executor = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "rtkcollector-mock-observer").apply { isDaemon = true }
        }
        try {
            executor.scheduleWithFixedDelay({ runCatching(observe) }, 0, 100, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (failure: Throwable) {
            runCatching { executor.shutdownNow() }
            throw failure
        }
        return AutoCloseable { executor.shutdownNow() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_START) alarmServiceStartId = startId
        when (intent?.action) {
            ACTION_START -> startRecording(intent)
            ACTION_STOP -> {
                val confirmation = RecordingStopConfirmation.pending()
                val confirmed = RecordingStopConfirmation.consume(intent.getStringExtra(EXTRA_STOP_CONFIRMATION),
                    SystemClock.elapsedRealtime(), activeSetupSessionId)
                val transition = intent.getStringExtra(EXTRA_STOP_ORIGIN) == "FIXED_BASE_TRANSITION" &&
                    activeSetupSessionId != null && intent.getStringExtra(EXTRA_STOP_OWNER) == activeSetupSessionId
                val terminalAlarm = intent.hasExtra(AlarmActions.GENERATION) && !alarmOwnsRecording()
                if (!confirmed && !transition && !terminalAlarm) return START_NOT_STICKY
                if (!intent.hasExtra(AlarmActions.GENERATION) || intent.getLongExtra(AlarmActions.GENERATION, -1) == alarmGeneration ||
                    alarmGeneration < 0 && !alarmOwnsRecording()) {
                    if (confirmed) {
                        alarmEffects?.revokePreviewsForStop() ?: AlarmAudioPlayer.revokePreviewsForStop()
                    }
                    retireMockSession()
                    if (alarmGeneration < 0) {
                        alarmGeneration = alarmGenerationSequence.incrementAndGet()
                        alarmPresentation.publish(AlarmBroadcastSnapshot(generation = alarmGeneration))
                        alarmEffects?.offer(AlarmDesiredState(alarmGeneration, 1, emptyList(), null, false))
                        broadcastAlarmState()
                    }
                    val origin = if (confirmed) "CONFIRMED_CONTROL" else if (transition) "FIXED_BASE_TRANSITION" else "TERMINAL_ALARM"
                    runCatching { sessionDiagnostics?.record("stop-source", origin, critical = true,
                        correlationId = stopContext.correlationId,
                        fields = mapOf("controlId" to (if (confirmed) confirmation?.controlId else origin).orEmpty(),
                            "ownerId" to activeSetupSessionId.orEmpty(),
                            "requestId" to (if (confirmed) confirmation?.requestId else null))) }
                    recordRuntimeDiagnostic(DiagnosticCategory.SERVICE, "NOTICE", { "Recording Stop accepted: $origin" },
                        { mapOf("ownerId" to activeSetupSessionId.orEmpty(), "correlationId" to stopContext.correlationId) })
                    stopRecording(sendShutdown = true, reason = RecordingStopReason.USER)
                    if (!alarmOwnsRecording()) requestAlarmExit()
                }
            }
            AlarmActions.ACK -> acknowledgeAlarm(intent, startId)
            ACTION_QUERY -> {
                broadcastState()
                if (!running.get() && !stopping.get() && !alarmKeepsAlive()) {
                    stopSelf(startId)
                }
            }
            ACTION_UPDATE_NTRIP -> updateNtrip(intent)
            ACTION_DISABLE_NTRIP -> rejectUnstagedSetupUpdate()
            ACTION_UPDATE_MOCK_LOCATION -> updateMockLocation(intent)
            ACTION_WRITE_PERSISTENT_RECEIVER_CONFIG -> writePersistentReceiverConfig(intent)
            ACTION_START_COORDINATE_AVERAGING -> startCoordinateAveraging()
            ACTION_STOP_COORDINATE_AVERAGING -> stopCoordinateAveraging()
        }
        if (intent?.action == ACTION_START) alarmServiceStartId = startId
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (!alarmOwnsRecording()) alarmController?.snapshot()?.let { alarmEffects?.retainTerminalOnExit(this, it) }
        alarmDestroyed = true
        routineNotificationDelivery?.retire(notificationEpoch)
        stopRecording(sendShutdown = false, reason = RecordingStopReason.SERVICE_DESTROYED)
        alarmController?.close()
        alarmEffects?.detach(this)
        if (alarmGeneration >= 0) runCatching { alarmEffects?.cancelAudio(alarmGeneration) }
        // Interrupt an in-flight read without waiting on the preference provider or its listener lock.
        runCatching { alarmSettingsThread.get()?.interrupt() }
        runCatching { alarmSettingsIo.execute(::closeAlarmSettingsSubscription) }
        alarmSettingsIo.shutdown()
        if (alarmUsbRegistered) runCatching { unregisterReceiver(alarmUsbReceiver) }
        if (usbPermissionRegistered) runCatching { unregisterReceiver(usbPermissionReceiver) }
        usbPermissionIntent?.cancel()
        runCatching { mockObserver?.close() }
        diagnosticSubscription?.close()
        diagnosticSubscription = null
        debugTicker?.cancel(false)
        diagnosticMaintenance.shutdown()
        receiverWatchdog.shutdown()
        receiverVerifier.shutdown()
        super.onDestroy()
    }

    private fun refreshAlarmSettings() {
        if (alarmDestroyed) return
        alarmSettingsFence.request()
        scheduleAlarmSettingsRead()
    }

    private fun scheduleAlarmSettingsRead() {
        if (alarmDestroyed || !alarmSettingsPending.compareAndSet(false, true)) return
        val scheduledRevision = alarmSettingsFence.requestedRevision
        runCatching { alarmSettingsIo.execute {
            var attempted = scheduledRevision
            try {
                while (!alarmDestroyed) {
                    val revision = alarmSettingsFence.requestedRevision
                    attempted = revision
                    val result = runCatching {
                        if (alarmSettingsSubscription == null)
                            alarmSettingsSubscription = alarmSettings.observeWrites(::refreshAlarmSettings)
                        alarmSettings.read()
                    }
                    offerAlarmSettingsRead(AlarmSettingsRead(revision, result))
                    if (alarmSettingsFence.requestedRevision == revision) break
                }
            } finally {
                alarmSettingsPending.set(false)
                if (alarmDestroyed) closeAlarmSettingsSubscription()
                else if (alarmSettingsFence.requestedRevision != attempted) scheduleAlarmSettingsRead()
            }
        } }.onFailure {
            alarmSettingsPending.set(false)
            offerAlarmSettingsRead(AlarmSettingsRead(scheduledRevision, Result.failure(it)))
        }
    }

    private fun offerAlarmSettingsRead(read: AlarmSettingsRead) {
        if (alarmDestroyed) return
        val previous = pendingAlarmSettingsRead.getAndUpdate { old ->
            if (old == null || old.revision < read.revision) read else old
        }
        if (previous != null) return
        alarmMain.post {
            val pending = pendingAlarmSettingsRead.getAndSet(null) ?: return@post
            if (!alarmDestroyed) pending.result.fold(
                onSuccess = { next ->
                    if (alarmSettingsFence.validate(pending.revision)) {
                        alarmSettingsSnapshot = next
                        val generation = alarmGeneration
                        if (generation >= 0) postAlarmSettings(generation, pending.revision, next)
                    }
                },
                onFailure = { reportAlarmSettingsUnavailable(pending.revision, it) })
        }
    }

    private fun closeAlarmSettingsSubscription() {
        runCatching { alarmSettingsSubscription?.close() }
        alarmSettingsSubscription = null
    }

    private fun reportAlarmSettingsUnavailable(revision: Long, failure: Throwable) {
        if (alarmDestroyed || revision != alarmSettingsFence.requestedRevision) return
        serviceDiagnostic(DiagnosticCode.ALARM_SETTINGS_SERVICE_UNAVAILABLE,
            DiagnosticSeverity.ERROR, operatorFailureCause(failure), DiagnosticLevel.VERBOSE)
        if (alarmSettingsFence.validatedRevision != 0L) return
        alarmPresentation.update(alarmGeneration) { it.copy(delivery = "Alarm settings unavailable; recording is unaffected.") }
        broadcastAlarmState()
    }

    private fun postAlarmSettings(generation: Long, revision: Long, settings: AlarmSettingsSnapshot) {
        if (!ownsAlarmSettings(generation, revision)) return
        val controller = alarmController ?: return
        if (!controller.post(AlarmCommand.SettingsChanged(generation, settings, SystemClock.elapsedRealtime(), revision)) &&
            controller.acceptsGeneration(generation)) {
            alarmMain.postDelayed({ postAlarmSettings(generation, revision, settings) }, 250)
        }
    }

    private fun beginAlarms(mode: SessionMode) {
        finishRecoveryPlayback(null, RecoveryStage.PLAYER_CANCELLED, SystemClock.elapsedRealtime())
        alarmController?.userStop(alarmGeneration)
        alarmGeneration = alarmGenerationSequence.incrementAndGet()
        alarmDeliveryDiagnosticOwner = OperatorDiagnosticOwner()
        receiverHealthDiagnosticOwner = OperatorDiagnosticOwner()
        positionAlarmDiagnosticOwner = OperatorDiagnosticOwner()
        recoveryEvidence.begin(alarmGeneration)
        val revision = alarmSettingsFence.bind(alarmGeneration)
        alarmReceiverLost.set(false); alarmProtocolLost.set(false); alarmPositionSequence.set(0)
        lastReportedReceiverFault = null
        alarmPositionAfter = Long.MIN_VALUE
        receiverAlarmRecovery.reset()
        alarmRtklibEpoch = AlarmRtklibEpochTracker()
        downloadTransferEvidence = TransferAlarmEvidence()
        downloadOperatorEvidence = TransferDiagnosticEvidence(TransferDirection.DOWNLOAD)
        correctionTxDiagnostics = CorrectionTxDiagnosticEvidence()
        uploadOperatorEvidence = TransferDiagnosticEvidence(TransferDirection.UPLOAD)
        boundUploadAlarm = null
        solverAlarmEvidence = SolverAlarmEvidence()
        alarmSolutionEvidence = AlarmSolutionEvidence()
        alarmLastDesired = AlarmDesiredState.EMPTY
        alarmPlaybackDeadline.select(null, SystemClock.elapsedRealtime())
        alarmPresentation.publish(AlarmBroadcastSnapshot(generation = alarmGeneration))
        alarmController?.post(AlarmCommand.Begin(alarmGeneration, alarmSettingsSnapshot, SystemClock.elapsedRealtime(),
            revision, mode, managedPlayback = true))
    }
    private fun raiseAlarm(key: AlarmCauseKey, detail: String) {
        alarmController?.post(AlarmCommand.CauseRaised(alarmGeneration, key, detail, SystemClock.elapsedRealtime()))
    }
    private fun raiseReceiverLossAlarm(detail: String, detached: Boolean = false,
        fault: ReceiverFault = ReceiverFault.DISCONNECTED) {
        boundUploadAlarm?.evidence?.receiverLost()
        val newEpisode = receiverAlarmRecovery.lost(detached)
        val now = SystemClock.elapsedRealtime()
        val attempt = recoveryEvidence.current()
        val active = if (newEpisode || attempt?.number == 0L || attempt?.has(RecoveryStage.FIRST_VALID_STREAM) == true)
            recoveryEvidence.retryEpisode(now) else attempt
        markRecovery(if (fault == ReceiverFault.DISCONNECTED) RecoveryStage.DISCONNECTED
            else RecoveryStage.COMMUNICATION_FAILED, now, active)
        postReceiverFault(detail, now, fault, newEpisode)
    }

    private fun postReceiverFault(detail: String, now: Long, fault: ReceiverFault, newEpisode: Boolean = false) {
        if (alarmController?.post(AlarmCommand.CauseRaised(alarmGeneration, RecordingAlarmEvidence.CONNECTION,
                detail, now, newEpisode = newEpisode, receiverFault = fault)) == true) {
            lastReportedReceiverFault = fault
        }
    }
    private fun recoverAlarm(key: AlarmCauseKey) {
        alarmController?.post(AlarmCommand.CauseRecovered(alarmGeneration, key, SystemClock.elapsedRealtime()))
    }

    private fun recordAlarmReduction(command: AlarmCommand, before: AlarmDesiredState, after: AlarmDesiredState) {
        val positionOwner = positionAlarmDiagnosticOwner
        if (command.generation != alarmGeneration) return
        val oldPosition = before.activeEpisodes.firstOrNull { it.id.cause == RecordingAlarmEvidence.POSITION }
        val position = after.activeEpisodes.firstOrNull { it.id.cause == RecordingAlarmEvidence.POSITION }
        val positionRecovered = when (command) {
            is AlarmCommand.Position -> command.evidence.valid
            is AlarmCommand.CauseRecovered -> command.streamProofPosition?.valid == true
            else -> false
        }
        when {
            position != null && position.id != oldPosition?.id ->
                runtimeDiagnostics.report(positionOwner.event(position.id.revision, DiagnosticCode.ALARM_POSITION_LOST,
                    DiagnosticSeverity.WARNING, DiagnosticCause.STALE))
            position != null && oldPosition != null && position.id == oldPosition.id &&
                position.acknowledged && !oldPosition.acknowledged ->
                runtimeDiagnostics.report(positionOwner.event(position.id.revision, DiagnosticCode.ALARM_POSITION_ACKNOWLEDGED,
                    DiagnosticSeverity.INFO, DiagnosticCause.UNKNOWN))
            position == null && oldPosition != null && positionRecovered ->
                runtimeDiagnostics.report(positionOwner.event(oldPosition.id.revision, DiagnosticCode.POSITION_RECOVERED,
                    DiagnosticSeverity.INFO, DiagnosticCause.RECOVERED))
        }
        val old = before.activeEpisodes.firstOrNull { it.id.cause == RecordingAlarmEvidence.CONNECTION }
        val now = after.activeEpisodes.firstOrNull { it.id.cause == RecordingAlarmEvidence.CONNECTION }
        when (command) {
            is AlarmCommand.CauseRaised -> if (now != null && old?.id != now.id)
                markRecovery(RecoveryStage.ALARM_RAISED, command.nowElapsedMillis,
                    recoveryEvidence.at(command.generation, command.nowElapsedMillis))
            is AlarmCommand.Acknowledge -> if (old != null && now != null && old.id == now.id &&
                now.acknowledged && !old.acknowledged)
                markRecovery(RecoveryStage.ALARM_ACKNOWLEDGED, command.nowElapsedMillis,
                    recoveryEvidence.at(command.generation, command.nowElapsedMillis))
            is AlarmCommand.CauseRecovered -> if (now == null && old != null)
                markRecovery(RecoveryStage.ALARM_CLEARED, command.nowElapsedMillis,
                    recoveryEvidence.at(command.generation, command.nowElapsedMillis))
            else -> Unit
        }
    }

    private fun postUploadAlarm(owner: BoundUploadAlarm, events: () -> List<TransferEvidence>) {
        if (boundUploadAlarm !== owner || casterUploadController !== owner.controller ||
            alarmGeneration != owner.generation || !running.get() || stopping.get()) return
        val diagnostics = uploadOperatorEvidence
        runCatching {
            val stamped = events()
            if (alarmGeneration == owner.generation && boundUploadAlarm === owner && !stopping.get()) {
                publishTransferDiagnostics(diagnostics, stamped)
                alarmController?.postTransfers(owner.generation, TransferDirection.UPLOAD, stamped)
            }
        }
    }

    private fun publishTransferDiagnostics(owner: TransferDiagnosticEvidence, events: List<TransferEvidence>) {
        events.forEach { evidence ->
            runCatching { owner.accept(evidence)?.let { runtimeDiagnostics.report(it) } }
        }
    }

    private fun serviceDiagnostic(code: DiagnosticCode, severity: DiagnosticSeverity, cause: DiagnosticCause,
        level: DiagnosticLevel = DiagnosticLevel.MINIMAL) {
        reportOperatorDecision({ runtimeDiagnostics.report(it, level) }, code, severity, cause)
    }
    private fun alarmOwnsRecording() = running.get() || stopping.get() || writers != null || runtime != null
    internal fun alarmKeepsAlive(now: Long = SystemClock.elapsedRealtime()): Boolean {
        val controller = alarmController ?: return false
        val generation = alarmGeneration
        if (!ownsAlarmGeneration(generation) || !controller.acceptsGeneration(generation)) return false
        val desired = controller.snapshot()
        val admitted = alarmLastDesired
        if (desired.managedPlayback && desired.terminalAlertPending && alarmSettingsFence.allows(desired)) {
            if (desired.cues.isEmpty()) return false
            if (admitted.generation == generation && admitted.terminalAlertPending && alarmSettingsFence.allows(admitted))
                return managedAlarmDeadline.allowed(generation, now)
        }
        if (desired.terminalAlertPending && alarmSettingsFence.allows(desired)) {
            if (desired == admitted || desired.audio != null && desired.audio == admitted.audio &&
                alarmSettingsFence.allows(admitted)) {
                return desired.audio?.let(alarmPlaybackDeadline::allowed) == true
            }
        }
        return controller.hasPendingTerminal(generation, now)
    }
    internal fun handleAlarmDesired(desired: AlarmDesiredState, now: Long = SystemClock.elapsedRealtime()) {
        if (alarmDestroyed || desired.generation < 0 || desired.generation != alarmGeneration) return
        val controller = alarmController ?: return
        if (!controller.isCurrent(desired)) return
        if (!alarmSettingsFence.allows(desired) || desired == alarmLastDesired) return
        val audio = desired.audio
        val selectionChanged = audio != alarmLastDesired.audio
        val mayStartTerminal = alarmController?.hasPendingTerminal(desired.generation, now) == true
        if (desired.managedPlayback) managedAlarmDeadline.reconcile(desired, now, mayStartTerminal)
        val decisionExpired = desired.terminalAlertPending && if (desired.managedPlayback)
            desired.cues.isNotEmpty() && !managedAlarmDeadline.allowed(desired.generation, now)
        else selectionChanged && audio != null && !mayStartTerminal
        if (selectionChanged) {
            alarmPlaybackDeadline.select(audio.takeUnless { decisionExpired }, now)
        }
        val delivery = if (decisionExpired) "Terminal alarm audio was not ready before the deadline."
        else alarmBroadcast.delivery.takeUnless {
            if (desired.managedPlayback) desired.activeEpisodes.isEmpty() && desired.cues.isEmpty()
            else desired.audio != alarmLastDesired.audio || desired.visibleEpisodes.isEmpty() && desired.audio == null
        }
        val previousCues = alarmLastDesired.cues
        alarmLastDesired = desired
        desired.cues.forEach { cue ->
            if (cue.id.episode.cause == RecordingAlarmEvidence.CONNECTION && cue.material is AlarmCueMaterial.Phrase &&
                previousCues.none { it.id == cue.id && it.dueAt == cue.dueAt }) {
                recoveryEvidence.at(desired.generation, cue.dueAt)?.let {
                    recoveryTimeline.mark(RecoveryStage.SPEECH_QUEUED, it.generation, it.number, now,
                        cue = cue.id.evidence(cue.dueAt))
                }
            }
        }
        val receiverLost = desired.activeEpisodes.any { it.id.cause.category == AlarmCategory.CONNECTION_LOST }
        val homeEpisodes = desired.activeEpisodes.filterNot { receiverLost && it.id.cause.category == AlarmCategory.POSITION_LOST }
        val rows = homeEpisodes.take(32).map(AlarmRow::fromEpisode)
        alarmPresentation.publish(AlarmBroadcastSnapshot(desired.generation,
            homeEpisodes.map { it.id.cause.category.title }.distinct().joinToString("; ").takeIf { it.isNotBlank() },
            desired.terminalAlertPending && homeEpisodes.isNotEmpty(),
            rows.filterNot { it.acknowledged }.map { it.token }, delivery, rows = rows,
            audibleEnabled = desired.audibleEnabled, retiredTransferIncidents = desired.retiredTransferIncidents))
        requestAlarmReconcile(desired)
        broadcastAlarmState()
        sessionDiagnostics?.record("recording-alarm-state", desired.activeEpisodes.map { it.id.cause.category.name }.distinct().joinToString(","))
        if (desired.managedPlayback && !alarmOwnsRecording() && !alarmKeepsAlive(now)) requestAlarmExit()
    }
    private fun requestAlarmReconcile(desired: AlarmDesiredState) {
        if (desired.generation != alarmGeneration || alarmDestroyed || !alarmSettingsFence.allows(desired) ||
            alarmController?.isCurrent(desired) != true) return
        alarmEffects?.offer(if (desired.audio != null && !alarmPlaybackDeadline.allowed(desired.audio))
            desired.copy(audio = null) else desired)
    }
    override fun ownsAlarmGeneration(generation: Long) = !alarmDestroyed && generation == alarmGeneration
    override fun ownsAlarmSettings(generation: Long, revision: Long) =
        ownsAlarmGeneration(generation) && alarmSettingsFence.allows(generation, revision)
    override fun ownsAlarmState(state: AlarmDesiredState): Boolean = ownsAlarmGeneration(state.generation) &&
        (state.isCancelOnly || alarmSettingsFence.allows(state) &&
            (!state.managedPlayback || alarmController?.isCurrent(state) == true))

    private fun currentAlarmCue(id: AlarmCueId, dueAt: Long, material: AlarmCueMaterial? = null): Boolean {
        val controller = alarmController ?: return false
        val desired = controller.snapshot()
        return desired.managedPlayback && id.episode.generation == desired.generation && ownsAlarmState(desired) &&
            desired.cues.any { it.id == id && it.dueAt == dueAt && it.ready && (material == null || it.material == material) }
    }

    override fun ownsAlarmCue(cue: AlarmCue): Boolean = currentAlarmCue(cue.id, cue.dueAt, cue.material) &&
        managedAlarmDeadline.allowed(cue.id.episode.generation, SystemClock.elapsedRealtime())

    override fun beginAlarmCue(ticket: AlarmCueAttempt): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (!alarmPlaybackForeground || !currentAlarmCue(ticket.cue, ticket.dueAt) ||
            !managedAlarmDeadline.begin(ticket, now)) return false
        val desired = alarmController?.snapshot()
        val cue = desired?.cues?.firstOrNull {
            it.id == ticket.cue && it.dueAt == ticket.dueAt && it.ready
        }
        val admissionTime = SystemClock.elapsedRealtime()
        val fresh = desired?.admitsReceiverCue(ticket.cue, ticket.dueAt, admissionTime) == true
        if (cue == null || desired == null || !ownsAlarmState(desired) || !fresh) {
            managedAlarmDeadline.release(ticket)
            if (cue != null && !fresh) {
                alarmController?.post(AlarmCommand.ReceiverCueExpired(ticket.generation, ticket.cue, ticket.dueAt, admissionTime))
            }
            return false
        }
        if (ticket.cue.episode.cause == RecordingAlarmEvidence.CONNECTION) {
            recoveryEvidence.at(ticket.generation, ticket.dueAt)?.let { attempt ->
                val witness = RecoveryPlayback(ticket, attempt)
                recoveryPlayback.getAndSet(witness)?.let { playbackMilestone(it, RecoveryStage.PLAYER_CANCELLED, now) }
                playbackMilestone(witness, RecoveryStage.PLAYER_CLAIMED, now)
            }
        }
        return true
    }

    override fun alarmSpeechProgress(id: AlarmCueId, dueAt: Long, preparation: Long, stage: AlarmSpeechStage, at: Long) {
        if (!ownsAlarmGeneration(id.episode.generation)) return
        if (stage == AlarmSpeechStage.FAILED && currentAlarmCue(id, dueAt)) {
            serviceDiagnostic(DiagnosticCode.ALARM_SPEECH_FAILED, DiagnosticSeverity.ERROR, DiagnosticCause.UNAVAILABLE)
        }
        if (id.episode.cause != RecordingAlarmEvidence.CONNECTION) return
        val attempt = recoveryEvidence.at(id.episode.generation, dueAt) ?: return
        val milestone = when (stage) {
            AlarmSpeechStage.REQUESTED -> RecoveryStage.SPEECH_REQUESTED
            AlarmSpeechStage.READY -> RecoveryStage.SPEECH_READY
            AlarmSpeechStage.FAILED -> RecoveryStage.SPEECH_FAILED
            AlarmSpeechStage.CANCELLED -> RecoveryStage.SPEECH_CANCELLED
        }
        recoveryTimeline.mark(milestone, attempt.generation, attempt.number, at, cue = id.evidence(dueAt, preparation))
    }

    override fun ownsAlarmAttempt(ticket: AlarmCueAttempt): Boolean = currentAlarmCue(ticket.cue, ticket.dueAt) &&
        managedAlarmDeadline.owns(ticket, SystemClock.elapsedRealtime())

    override fun mayWriteFirstPcm(ticket: AlarmCueAttempt): Boolean {
        if (!ownsAlarmAttempt(ticket)) return false
        val desired = alarmController?.snapshot() ?: return false
        if (!ownsAlarmState(desired) || desired.cues.none { it.id == ticket.cue && it.dueAt == ticket.dueAt && it.ready }) {
            return false
        }
        val now = SystemClock.elapsedRealtime()
        if (desired.admitsReceiverCue(ticket.cue, ticket.dueAt, now)) return true
        alarmController?.post(AlarmCommand.ReceiverCueExpired(ticket.generation, ticket.cue, ticket.dueAt, now))
        return false
    }

    override fun alarmCueProgress(ticket: AlarmCueAttempt, status: AlarmEffectStatus) {
        if (ownsAlarmAttempt(ticket)) managedAlarmDeadline.progress(ticket, status, SystemClock.elapsedRealtime())
    }

    override fun alarmPlaybackIssue(ticket: AlarmCueAttempt, issue: AlarmPlaybackIssue) {
        if (!ownsAlarmAttempt(ticket)) return
        val code = when (issue) {
            AlarmPlaybackIssue.FOCUS -> DiagnosticCode.ALARM_FOCUS_FAILED
            AlarmPlaybackIssue.CLIP, AlarmPlaybackIssue.CLIP_TIMEOUT -> DiagnosticCode.ALARM_CLIP_FAILED
            AlarmPlaybackIssue.SOUND_FALLBACK -> DiagnosticCode.ALARM_SOUND_FALLBACK
            AlarmPlaybackIssue.ROUTE_FALLBACK -> DiagnosticCode.ALARM_ROUTE_FALLBACK
        }
        val severity = if (issue == AlarmPlaybackIssue.SOUND_FALLBACK || issue == AlarmPlaybackIssue.ROUTE_FALLBACK)
            DiagnosticSeverity.WARNING else DiagnosticSeverity.ERROR
        val cause = if (issue == AlarmPlaybackIssue.CLIP_TIMEOUT) DiagnosticCause.TIMEOUT else DiagnosticCause.UNAVAILABLE
        runCatching {
            runtimeDiagnostics.report(alarmDeliveryDiagnosticOwner.event(ticket.attempt, code, severity, cause),
                DiagnosticLevel.VERBOSE)
        }
    }

    override fun alarmCueStarted(ticket: AlarmCueAttempt, startedElapsedMillis: Long) {
        if (ownsAlarmAttempt(ticket)) {
            if (ticket.cue.episode.cause == RecordingAlarmEvidence.CONNECTION) {
                val witness = recoveryPlayback.get()
                if (witness != null && witness.ticket == ticket && !witness.started &&
                    recoveryPlayback.compareAndSet(witness, witness.copy(started = true))) {
                    playbackMilestone(witness, RecoveryStage.PLAYER_STARTED, startedElapsedMillis)
                }
            }
            if (ticket.cue.receiverWaiting) alarmController?.post(AlarmCommand.CueStarted(ticket, startedElapsedMillis))
        }
    }

    private fun cancelReceiverWaitingAttempt(ticket: AlarmCueAttempt, now: Long) {
        if (!ticket.cue.receiverWaiting || !ownsAlarmGeneration(ticket.generation)) return
        alarmController?.post(AlarmCommand.CueFinished(ticket.generation, ticket.cue, ticket.attempt,
            played = false, nowElapsedMillis = now, dueAt = ticket.dueAt, repeatOnFailure = false, cancelled = true))
    }

    override fun endAlarmCue(ticket: AlarmCueAttempt, played: Boolean?, repeatOnFailure: Boolean) {
        val current = played != null && ownsAlarmAttempt(ticket)
        managedAlarmDeadline.release(ticket)
        if (!current || played == null) {
            finishRecoveryPlayback(ticket, RecoveryStage.PLAYER_CANCELLED, SystemClock.elapsedRealtime())
            cancelReceiverWaitingAttempt(ticket, SystemClock.elapsedRealtime())
            return
        }
        finishRecoveryPlayback(ticket, if (played) RecoveryStage.PLAYER_FINISHED else RecoveryStage.PLAYER_FAILED,
            SystemClock.elapsedRealtime())
        if (!played) {
            val settingsRevision = alarmSettingsFence.validatedRevision
            alarmMain.post {
                if (ownsAlarmSettings(ticket.generation, settingsRevision) &&
                    alarmController?.acceptsGeneration(ticket.generation) == true) {
                    if (alarmPresentation.update(ticket.generation) {
                            it.copy(delivery = "Alarm audio needs attention.")
                        } != null) broadcastAlarmState()
                }
            }
        }
        alarmController?.post(AlarmCommand.CueFinished(ticket.generation, ticket.cue, ticket.attempt, played,
            SystemClock.elapsedRealtime(), ticket.dueAt, repeatOnFailure))
    }

    override fun managedAlarmFailed(ticket: AlarmCueAttempt) {
        if (!ownsAlarmAttempt(ticket) || !managedAlarmDeadline.fail(ticket)) return
        finishRecoveryPlayback(ticket, RecoveryStage.PLAYER_FAILED, SystemClock.elapsedRealtime())
        cancelReceiverWaitingAttempt(ticket, SystemClock.elapsedRealtime())
        val desired = alarmController?.snapshot() ?: return
        if (desired.generation == ticket.generation) {
            alarmDeliveryFailed("audio", desired)
            requestAlarmReconcile(desired)
        }
        if (!alarmOwnsRecording() && !alarmKeepsAlive()) requestAlarmExit()
    }
    override fun alarmStartId() = alarmServiceStartId
    private fun requestAlarmExit() {
        val generation = alarmGeneration
        val effects = alarmEffects
        if (effects != null) effects.requestExit(this, generation)
        else {
            val startId = alarmServiceStartId
            alarmMain.post { runCatching { finishAlarmService(generation, startId) } }
        }
    }
    override fun finishAlarmService(generation: Long, startId: Int) {
        if (ownsAlarmGeneration(generation) && !alarmOwnsRecording() && !alarmKeepsAlive()) stopSelfResult(startId)
    }
    override fun alarmPrefersBluetooth() = alarmSettingsSnapshot.preferBluetoothAudio
    override fun alarmAudioStatusChanged(generation: Long, revision: Long, status: AlarmEffectStatus, message: String?) {
        val origin = alarmLastDesired
        if (!ownsAlarmState(origin) || generation != origin.generation || revision != origin.revision) return
        origin.audio?.let { selection ->
            alarmPlaybackDeadline.report(selection, status, SystemClock.elapsedRealtime())
            if (!alarmPlaybackDeadline.allowed(selection)) alarmEffects?.suppress(selection)
        }
        alarmMain.post {
            if (origin == alarmLastDesired && ownsAlarmState(origin)) {
                if (status == AlarmEffectStatus.FAILED) runCatching {
                    runtimeDiagnostics.report(alarmDeliveryDiagnosticOwner.event(origin.revision,
                        DiagnosticCode.ALARM_AUDIO_DELIVERY_FAILED, DiagnosticSeverity.ERROR,
                        DiagnosticCause.UNAVAILABLE), DiagnosticLevel.VERBOSE)
                }
                if (alarmAudioStatus != AlarmEffectStatus.FAILED || message != null)
                    alarmPresentation.update(origin.generation) {
                        it.copy(delivery = message?.let { "Alarm audio needs attention." })
                    }
                broadcastAlarmState()
                requestAlarmReconcile(origin)
            }
        }
    }
    override fun alarmDeliveryFailed(lane: String) {
        alarmDeliveryFailed(lane, alarmLastDesired)
    }
    override fun alarmDeliveryFailed(lane: String, state: AlarmDesiredState) {
        alarmMain.post {
            if (ownsAlarmState(state) &&
                state.revision == alarmLastDesired.revision && state.generation == alarmLastDesired.generation) {
                val safeLane = lane.takeIf { it in setOf("audio", "notification", "audio routing", "audio (timeout)",
                    "foreground", "foreground playback", "service exit") } ?: "delivery"
                alarmPresentation.update(state.generation) { it.copy(delivery = "Alarm $safeLane delivery unavailable.") }
                broadcastAlarmState()
                // The notification worker owns that failure, including when Home is absent.
                if (safeLane != "notification") {
                    val code = when (safeLane) {
                        "foreground", "foreground playback" -> DiagnosticCode.ALARM_FOREGROUND_PROMOTION_FAILED
                        "audio (timeout)" -> DiagnosticCode.ALARM_PLAYBACK_TIMEOUT
                        else -> DiagnosticCode.ALARM_AUDIO_DELIVERY_FAILED
                    }
                    val cause = if (code == DiagnosticCode.ALARM_PLAYBACK_TIMEOUT) DiagnosticCause.TIMEOUT
                        else DiagnosticCause.UNAVAILABLE
                    val floor = if (code == DiagnosticCode.ALARM_PLAYBACK_TIMEOUT) DiagnosticLevel.MINIMAL
                        else DiagnosticLevel.VERBOSE
                    runCatching {
                        runtimeDiagnostics.report(alarmDeliveryDiagnosticOwner.event(
                            state.revision, code, DiagnosticSeverity.ERROR, cause), floor)
                    }
                }
            }
        }
    }
    private fun checkAlarmPlaybackDeadline(now: Long) {
        sampleAlarmEnvironment(now)
        if (managedAlarmDeadline.expire(alarmGeneration, now) {
            finishRecoveryPlayback(it, RecoveryStage.PLAYER_CANCELLED, now)
            cancelReceiverWaitingAttempt(it, now)
        }) {
            alarmController?.snapshot()?.let {
                alarmDeliveryFailed("audio (timeout)", it)
                requestAlarmReconcile(it)
            }
        }
        alarmPlaybackDeadline.expire(now, alarmEffects?.lastAudioProgress())?.let { expired ->
            runCatching { alarmEffects?.suppress(expired) }
            alarmController?.snapshot()?.let(::requestAlarmReconcile)
            alarmController?.snapshot()?.takeIf { it.audio == expired }?.let { alarmDeliveryFailed("audio (timeout)", it) }
        }
        if (!alarmOwnsRecording() && !alarmKeepsAlive()) requestAlarmExit()
    }

    private fun sampleAlarmEnvironment(now: Long) {
        val generation = alarmGeneration
        fun current() = generation >= 0 && ownsAlarmGeneration(generation) && running.get() &&
            !stopping.get() && observedDiagnosticLevel?.includes(DiagnosticLevel.VERBOSE) == true
        fun audible(): Boolean {
            val presentation = alarmBroadcast
            return presentation.generation == generation && presentation.audibleEnabled
        }
        if (now < nextAlarmEnvironmentSample || !current()) return
        nextAlarmEnvironmentSample = now + 5_000L
        runCatching {
            // A stalled platform query never queues another query or holds the alarm/capture worker.
            alarmEnvironmentProbe.execute {
                if (!current()) return@execute
                val batteryExempt = batteryOptimisationExemption(this)
                if (current()) batteryRestrictionEvidence.observe(batteryExempt) {
                    current() && runtimeDiagnostics.report(it, DiagnosticLevel.VERBOSE)
                }
                if (!current() || !audible()) return@execute
                val environment = readAlarmAudioEnvironment(this)
                if (current() && audible()) alarmAudibilityEvidence.observe(generation, environment) { code ->
                    if (current() && audible()) serviceDiagnostic(code, DiagnosticSeverity.WARNING,
                        DiagnosticCause.UNAVAILABLE, DiagnosticLevel.VERBOSE)
                }
            }
        }
    }

    override fun applyAlarmForeground(desired: AlarmDesiredState, current: () -> Boolean): Boolean {
        if (!ownsAlarmGeneration(desired.generation) || !current()) return false
        val ownsRecording = alarmOwnsRecording()
        val audio = if (desired.managedPlayback) desired.cues.isNotEmpty() &&
            managedAlarmDeadline.allowed(desired.generation, SystemClock.elapsedRealtime())
        else desired.audio?.let(alarmPlaybackDeadline::allowed) == true
        val mode = if (desired.managedPlayback) AlarmForegroundPolicy.managedMode(ownsRecording, desired.terminalAlertPending, audio)
        else AlarmForegroundPolicy.mode(ownsRecording, desired.terminalAlertPending, alarmAudioStatus, desired.audio != null, audio)
        if (mode == AlarmServiceMode.IDLE) {
            requestAlarmExit(); return false
        }
        if (audio != alarmPlaybackForeground || audio && mode != alarmPlaybackMode) {
            val text = if (ownsRecording) recordingNotificationText(state) else "Recording stopped. Alarm active."
            val mask = AlarmForegroundPolicy.types(ownsRecording, audio)
            val promoted = runCatching {
                if (!current()) return false
                publishRecordingNotification(text, if (!ownsRecording && desired.terminalAlertPending) desired.generation else null)
                if (!current()) return false
                if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification(text), mask)
                else startForeground(NOTIFICATION_ID, notification(text))
                alarmPlaybackForeground = audio
                alarmPlaybackMode = mode
            }.isSuccess
            if (!promoted) {
                if (desired.managedPlayback && current()) managedAlarmDeadline.fail(desired.generation)
                desired.audio?.let {
                    alarmPlaybackDeadline.report(it, AlarmEffectStatus.FAILED, SystemClock.elapsedRealtime())
                    alarmEffects?.suppress(it)
                }
                if (current()) alarmDeliveryFailed("foreground playback", desired)
                if (!ownsRecording) requestAlarmExit()
                return false
            }
        }
        return audio && current() && ownsAlarmGeneration(desired.generation)
    }
    private fun acknowledgeAlarm(intent: Intent, startId: Int) {
        val generation = intent.getLongExtra(AlarmActions.GENERATION, -1)
        if (generation >= 0 && generation == alarmGeneration) {
            val desired = alarmController?.snapshot()?.takeIf { it.generation == generation }
            val token = intent.getStringExtra(AlarmActions.TOKEN)
            val episode = desired?.activeEpisodes.orEmpty().singleOrNull {
                !it.acknowledged && AlarmActions.token(it.id) == token
            }
            val presented = alarmBroadcast
            if (episode != null && presented.generation == generation &&
                presented.rows.any { it.token == token && !it.acknowledged }) {
                alarmController?.post(AlarmCommand.Acknowledge(generation, setOf(episode.id), SystemClock.elapsedRealtime()))
            }
        } else {
            AlarmNotificationAck.from(intent)?.let { alarmEffects?.acknowledge(it) }
            if (!alarmOwnsRecording() && alarmGeneration < 0) {
                alarmPresentation.retire(generation)
                broadcastAlarmState()
            }
        }
        if (!alarmOwnsRecording() && !alarmKeepsAlive()) stopSelf(startId)
    }
    private fun Intent.putAlarmState() {
        putAlarmSnapshot(alarmBroadcast)
    }
    private fun broadcastAlarmState() {
        alarmStateBroadcaster?.offer(alarmBroadcast)
    }
    private fun offerAlarmPosition(candidate: SolutionCandidate, receivedElapsedMillis: Long) {
        if (!running.get() || !alarmSourceSelector.accept(candidate.sourceId)) return
        offerSelectedAlarmPosition(candidate, receivedElapsedMillis)
    }
    private fun offerSelectedAlarmPosition(candidate: SolutionCandidate, receivedElapsedMillis: Long,
        admit: () -> Boolean = { true }) {
        val revision = usbReadFence.beforeRead()
        usbReadFence.publish(revision, {
            running.get() && !sessionCancellation.isCancelled && !usbRecoveryNeeded.get() &&
                !alarmReceiverLost.get() && receivedElapsedMillis >= alarmPositionAfter && admit()
        }) {
            alarmSolutionEvidence.accept(candidate, alarmPositionSequence.incrementAndGet(), receivedElapsedMillis,
                screenSolutionPolicy, alarmSettingsSnapshot.positionLossDelayMillis)?.let {
                if (it.valid) markRecovery(RecoveryStage.FIRST_SELECTED_FIX, it.receivedElapsedMillis)
                alarmController?.post(AlarmCommand.Position(alarmGeneration, it))
            }
        }
    }

    private fun authorizedStartIntent(incoming: Intent, snapshot: RunningSetupSnapshot): Intent {
        val config = snapshot.config
        config.validateObservationStorage()
        val usb = incoming.usbDevice() ?: throw IllegalArgumentException("No USB device supplied.")
        require(!config.nativeUbloxOnly || org.rtkcollector.app.profile.isNativeUbloxUsb(usb.vendorId, usb.productId)) {
            "The selected USB profile requires a native u-blox device."
        }
        val baseId = snapshot.profileIds[ActiveSetupOptionKey.BASE_COORDINATE]
        val basePosition = if (config.workflowId == "fixed-base") {
            val selectedBaseId = baseId?.takeIf(String::isNotBlank)
                ?: throw IllegalArgumentException("Accepted base coordinate does not match the validated setup.")
            RecordingSetupBridge.serviceBasePosition(snapshot.sessionId)?.also { coordinate ->
                require(coordinate.id == selectedBaseId) { "Accepted base coordinate does not match the validated setup." }
            } ?: throw IllegalArgumentException("Validated base coordinate is unavailable.")
        } else null
        return Intent(this, RecordingForegroundService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_USB_DEVICE, usb)
            putExtra(EXTRA_PROFILE_BAUD, config.profileBaud)
            putExtra(EXTRA_SERIAL_BAUD, config.serialBaud)
            putStringArrayListExtra(EXTRA_INIT_COMMANDS, ArrayList(config.initCommands))
            putStringArrayListExtra(EXTRA_BAUD_SWITCH_COMMANDS, ArrayList(config.baudSwitchCommands))
            putStringArrayListExtra(EXTRA_MODE_COMMANDS, ArrayList(config.modeCommands))
            putStringArrayListExtra(EXTRA_SHUTDOWN_COMMANDS, ArrayList(config.shutdownCommands))
            putExtra(EXTRA_WORKFLOW_ID, config.workflowId)
            putExtra(EXTRA_WORKFLOW_NAME, config.workflowName)
            putExtra(EXTRA_RECEIVER_ROLE, when (config.workflowId) {
                "fixed-base" -> "FIXED_BASE"
                "base-calibration" -> "BASE_CALIBRATION"
                else -> "ROVER"
            })
            putExtra(EXTRA_RECEIVER_PROFILE_ID, config.receiverProfileId)
            putExtra(EXTRA_COMMAND_PROFILE_ID, config.commandProfileId)
            putExtra(EXTRA_UM980_PROFILE_ID, config.commandProfileId)
            putExtra(EXTRA_COMMAND_RECEIVER_FAMILY, config.commandReceiverFamily)
            putExtra(EXTRA_COMMAND_SATELLITE_TELEMETRY, config.satelliteTelemetry.storageId)
            putExtra(EXTRA_USB_BAUD_PROFILE_ID, config.usbBaudProfileId)
            putExtra(EXTRA_NTRIP_ENABLED, config.ntrip.enabled)
            putExtra(EXTRA_NTRIP_HOST, config.ntrip.host)
            putExtra(EXTRA_NTRIP_PORT, config.ntrip.port)
            putExtra(EXTRA_NTRIP_TRANSPORT_MODE, config.ntrip.transportMode.name)
            putExtra(EXTRA_NTRIP_TLS_VERIFICATION, config.ntrip.tlsVerification.storageValue)
            putExtra(EXTRA_NTRIP_UNSAFE_TLS_ACKNOWLEDGED, config.ntrip.unsafeTlsAcknowledged)
            putExtra(EXTRA_NTRIP_MOUNTPOINT, config.ntrip.mountpoint)
            putExtra(EXTRA_NTRIP_PROTOCOL_POLICY, config.ntrip.protocolPolicy)
            putExtra(EXTRA_NTRIP_USERNAME, config.ntrip.username)
            putExtra(EXTRA_NTRIP_PASSWORD, config.ntrip.password.orEmpty())
            putExtra(EXTRA_NTRIP_SECRET_REF, config.ntrip.secretRef)
            putExtra(EXTRA_NTRIP_GGA, "")
            putExtra(EXTRA_NTRIP_SEND_TO_RECEIVER, config.workflowId in setOf(
                "rover-ntrip", "rover-ntrip-rtklib", "base-calibration",
            ))
            putExtra(EXTRA_NTRIP_STATION_ID, config.ntrip.stationId)
            config.ntrip.baseLatDeg?.let { putExtra(EXTRA_NTRIP_BASE_LAT, it) }
            config.ntrip.baseLonDeg?.let { putExtra(EXTRA_NTRIP_BASE_LON, it) }
            putExtra(EXTRA_NTRIP_CASTER_PROFILE_ID, snapshot.profileIds[ActiveSetupOptionKey.NTRIP_CASTER])
            putExtra(EXTRA_NTRIP_MOUNTPOINT_PROFILE_ID, snapshot.profileIds[ActiveSetupOptionKey.NTRIP_MOUNTPOINT])
            putExtra(EXTRA_BASE_CASTER_UPLOAD_ENABLED, config.casterUpload.enabled)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_HOST, config.casterUpload.host)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_PORT, config.casterUpload.port)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_TRANSPORT_MODE, config.casterUpload.transportMode.name)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_TLS_VERIFICATION, config.casterUpload.tlsVerification.storageValue)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_UNSAFE_TLS_ACKNOWLEDGED, config.casterUpload.unsafeTlsAcknowledged)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_MOUNTPOINT, config.casterUpload.mountpoint)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_USERNAME, config.casterUpload.username)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_USERNAME_PRESENT, config.casterUpload.username.isNotBlank())
            putExtra(EXTRA_BASE_CASTER_UPLOAD_PASSWORD, config.casterUpload.password.orEmpty())
            putExtra(EXTRA_BASE_CASTER_UPLOAD_SECRET_REF, config.casterUpload.secretRef)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_PROTOCOL_POLICY, config.casterUpload.protocolPolicy)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_RETRY_MODE, config.casterUpload.retryMode.name)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_FIXED_RECONNECT_DELAY_SECONDS, config.casterUpload.fixedReconnectDelaySeconds)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_ADAPTIVE_INITIAL_DELAY_SECONDS, config.casterUpload.adaptiveInitialDelaySeconds)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_ADAPTIVE_MAX_DELAY_SECONDS, config.casterUpload.adaptiveMaxDelaySeconds)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_STOP_AFTER_FAILURES_ENABLED, config.casterUpload.stopAfterFailuresEnabled)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_STOP_AFTER_CONSECUTIVE_FAILURES, config.casterUpload.stopAfterConsecutiveFailures)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_SAFETY_RULES_ENABLED, config.casterUpload.safetyRulesEnabled)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_SAFETY_RULES_FORCED,
                config.casterUpload.effectiveSafetyRulesEnabled && !config.casterUpload.safetyRulesEnabled)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_SAFETY_MAX_BITRATE_KBPS, config.casterUpload.safetyMaxBitrateKbps)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_SAFETY_BITRATE_WINDOW_SECONDS, config.casterUpload.safetyBitrateWindowSeconds)
            putExtra(EXTRA_BASE_CASTER_UPLOAD_SAFETY_MAX_SESSION_UPLOAD_MB, config.casterUpload.safetyMaxSessionUploadMb)
            putExtra(EXTRA_RECORDING_POLICY_ID, snapshot.recordingOutputProfile.id)
            putExtra(EXTRA_RECORD_NTRIP_CORRECTION_INPUT, config.recording.recordNtripCorrectionInput)
            putExtra(EXTRA_EXPORT_NMEA, config.recording.exportNmea)
            putExtra(EXTRA_PPP_NMEA_GGA_QUALITY, config.recording.pppNmeaGgaQuality)
            putExtra(EXTRA_EXPORT_JSON_SOLUTION, config.recording.exportJsonSolution)
            putExtra(EXTRA_RECORD_REMOTE_BASE_RAW, config.recording.recordRemoteBaseRaw)
            putExtra(EXTRA_ENABLE_MOCK_LOCATION, config.recording.enableMockLocation)
            putExtra(EXTRA_MOCK_LOCATION_RATE_HZ, config.recording.mockLocationRateHz)
            putExtra(EXTRA_STORAGE_PROFILE_ID, config.storage.id)
            putExtra(EXTRA_STORAGE_KIND, config.storage.kind)
            putExtra(EXTRA_STORAGE_TREE_URI, config.storage.treeUri)
            putExtra(EXTRA_RTKLIB_PROFILE_ID, config.rtklib.profileId)
            putExtra(EXTRA_RTKLIB_ENABLED, config.rtklib.enabled)
            putExtra(EXTRA_RTKLIB_PRESET, config.rtklib.preset)
            putExtra(EXTRA_RTKLIB_SNAPSHOT_ID, config.rtklib.snapshotId)
            putExtra(EXTRA_RTKLIB_ROUTE_PLAN, config.rtklib.routePlan)
            putExtra(EXTRA_RTKLIB_VALIDATION_SUMMARY, config.rtklib.validationSummary)
            putExtra(EXTRA_RTKLIB_OUTPUT_NMEA, config.rtklib.outputNmea)
            putExtra(EXTRA_RTKLIB_OUTPUT_POS, config.rtklib.outputPos)
            putExtra(EXTRA_RTKLIB_MAX_ROVER_QUEUE_BYTES, config.rtklib.maxRoverQueueBytes)
            putExtra(EXTRA_RTKLIB_MAX_CORRECTION_QUEUE_BYTES, config.rtklib.maxCorrectionQueueBytes)
            putExtra(EXTRA_RTKLIB_FREQUENCY_COUNT, config.rtklib.frequencyCount)
            putExtra(EXTRA_RTKLIB_SERVER_CYCLE_MILLIS, config.rtklib.serverCycleMillis)
            putExtra(EXTRA_RTKLIB_SERVER_BUFFER_BYTES, config.rtklib.serverBufferBytes)
            putExtra(EXTRA_RTKLIB_SOLUTION_BUFFER_BYTES, config.rtklib.solutionBufferBytes)
            putExtra(EXTRA_SOLUTION_POLICY_PROFILE_ID, config.solutionPolicy.profileId)
            putExtra(EXTRA_SOLUTION_SCREEN_POLICY, config.solutionPolicy.screenPolicy.name)
            putExtra(EXTRA_SOLUTION_MOCK_POLICY, config.solutionPolicy.mockPolicy.name)
            putStringArrayListExtra(EXTRA_EXPECTED_ARTIFACTS, ArrayList(config.expectedSessionArtifactNames))
            putExtra(EXTRA_BASE_COORDINATE_ID, baseId)
            if (basePosition != null) {
                putExtra(EXTRA_BASE_POSITION_JSON, BasePositionJsonCodec.encode(basePosition))
                putExtra(EXTRA_BASE_COORDINATE_NAME, basePosition.name)
                putExtra(EXTRA_BASE_COORDINATE_METHOD, basePosition.method)
                putExtra(EXTRA_COORDINATE_SOURCE, basePosition.sourceDescription)
            }
            putExtra(EXTRA_SETTINGS_SET_NAME, snapshot.settingsSetLabel)
            putExtra(EXTRA_SETTINGS_COMMAND_PROFILE_NAME, snapshot.commandProfileName)
            putExtra(EXTRA_SETTINGS_USB_BAUD_PROFILE_NAME, config.usbBaudProfileId)
            putExtra(EXTRA_SETTINGS_NTRIP_CASTER_PROFILE_NAME,
                snapshot.profileIds[ActiveSetupOptionKey.NTRIP_CASTER] ?: "NTRIP disabled")
            putExtra(EXTRA_SETTINGS_RECORDING_OUTPUT_PROFILE_NAME, snapshot.recordingOutputProfile.name)
            putExtra(EXTRA_SETTINGS_STORAGE_PROFILE_NAME, snapshot.storageProfileLabel)
        }
    }

    private fun startRecording(incoming: Intent) {
        if (stopping.get() || stopDispatcher.isBusy || startupOwner.isBusy) {
            RecordingSetupBridge.cancelStart(incoming.getStringExtra(EXTRA_SETUP_TOKEN))
            runCatching { broadcastState() }
            return
        }
        if (!running.compareAndSet(false, true)) {
            RecordingSetupBridge.cancelStart(incoming.getStringExtra(EXTRA_SETUP_TOKEN))
            return
        }
        receiverConnectionLease = ProcessReceiverConnectionOwnership.tryAcquire()
        if (receiverConnectionLease == null) {
            running.set(false)
            RecordingSetupBridge.cancelStart(incoming.getStringExtra(EXTRA_SETUP_TOKEN))
            state = state.copy(running = false, lifecycle = RecordingLifecycleState.FAILED,
                lastError = "Receiver is busy with maintenance. Wait for it to finish before Start.",
                errorCategory = RecordingErrorCategory.SERVICE_LIFECYCLE,
                errorSeverity = RecordingErrorSeverity.DEGRADED)
            broadcastState()
            if (!alarmKeepsAlive()) stopSelf()
            return
        }
        // Check after taking receiver ownership, before accepting a new setup or opening any resources.
        if (ActiveRecordingSessionRegistry.hasStartBlockingOwnership()) {
            RecordingSetupBridge.cancelStart(incoming.getStringExtra(EXTRA_SETUP_TOKEN))
            releaseReceiverConnectionLease()
            running.set(false)
            state = state.copy(running = false, lifecycle = RecordingLifecycleState.FAILED,
                lastError = "Previous recording files are still finalizing. Wait before pressing Start.",
                errorCategory = RecordingErrorCategory.SERVICE_LIFECYCLE,
                errorSeverity = RecordingErrorSeverity.DEGRADED)
            broadcastState()
            if (!alarmKeepsAlive()) stopSelf()
            return
        }
        retainedStorageFailureReport = SessionWriterCloseReport()
        earlyRawCloseFailure.set(false)
        rawReaderOwnsStorage.set(false)
        synchronized(coordinateAveragingController) {
            coordinateAveragingController.beginSession(System.currentTimeMillis())
            updateCoordinateAverageState(null)
        }
        stopContext = RecordingStopContext()
        essentialStopSealed.set(false)
        recordRuntimeDiagnostic(DiagnosticCategory.SERVICE, "NOTICE", { "Recording start requested." })
        val snapshot = runCatching {
            val token = incoming.getStringExtra(EXTRA_SETUP_TOKEN)
            require(!token.isNullOrBlank()) { "Validated recording setup is required." }
            RecordingSetupBridge.acceptStart(token)
                ?: throw IllegalArgumentException("Validated recording setup expired; retry Start.")
        }.getOrElse {
            RecordingSetupBridge.cancelStart(incoming.getStringExtra(EXTRA_SETUP_TOKEN))
            releaseReceiverConnectionLease()
            running.set(false)
            state = state.copy(running = false, lifecycle = RecordingLifecycleState.FAILED,
                lastError = "Validated recording setup is required; retry Start.",
                errorCategory = RecordingErrorCategory.SERVICE_LIFECYCLE,
                errorSeverity = RecordingErrorSeverity.FATAL)
            recordRuntimeDiagnostic(DiagnosticCategory.SERVICE, "ERROR", { "Start rejected: validated setup unavailable." })
            broadcastState()
            if (!alarmKeepsAlive()) stopSelf()
            return
        }
        activeSetupSessionId = snapshot.sessionId
        lastSetupReceipt = null
        startedSetupState = null
        latestAcceptedSetupState = null
        val intent = try {
            authorizedStartIntent(incoming, snapshot)
        } catch (_: Throwable) {
            RecordingSetupBridge.stop(snapshot.sessionId)
            releaseReceiverConnectionLease()
            activeSetupSessionId = null
            running.set(false)
            state = state.copy(running = false, lifecycle = RecordingLifecycleState.FAILED,
                lastError = "Validated recording setup could not be prepared.",
                errorCategory = RecordingErrorCategory.SERVICE_LIFECYCLE,
                errorSeverity = RecordingErrorSeverity.FATAL)
            recordRuntimeDiagnostic(DiagnosticCategory.SERVICE, "ERROR", { "Start rejected: setup preparation failed." })
            broadcastState()
            if (!alarmKeepsAlive()) stopSelf()
            return
        }
        if (stopping.get()) {
            releaseReceiverConnectionLease()
            running.set(false)
            RecordingSetupBridge.stop(snapshot.sessionId)
            activeSetupSessionId = null
            runCatching { broadcastState() }
            return
        }
        startedSetupState = requireNotNull(RecordingSetupBridge.current())
        RecordingStopConfirmation.activate(snapshot.sessionId) { outcome, request ->
            when (outcome) {
                "dispatch-failed" -> serviceDiagnostic(DiagnosticCode.STOP_DISPATCH_FAILED,
                    DiagnosticSeverity.ERROR, DiagnosticCause.UNAVAILABLE)
                "unavailable" -> serviceDiagnostic(DiagnosticCode.STOP_CONFIRMATION_UNAVAILABLE,
                    DiagnosticSeverity.WARNING, DiagnosticCause.UNAVAILABLE, DiagnosticLevel.VERBOSE)
                else -> recordRuntimeDiagnostic(DiagnosticCategory.SERVICE, "NOTICE", { "Stop confirmation: $outcome" },
                    { mapOf("controlId" to request.controlId, "ownerId" to request.ownerId, "requestId" to request.requestId) })
            }
            sessionDiagnostics?.record("stop-confirmation", outcome, critical = true,
                correlationId = stopContext.correlationId,
                fields = mapOf("controlId" to request.controlId, "ownerId" to request.ownerId,
                    "requestId" to request.requestId))
        }
        beginAlarms(sessionModeFrom(intent.getStringExtra(EXTRA_RECEIVER_ROLE)))
        latestAcceptedSetupState = startedSetupState
        shutdownSent.set(false)
        ntripReconnectRequested.set(false)
        activeWorkflowUsesNtrip = false
        activeSatelliteTelemetry = SatelliteTelemetryCapability.fromStorageId(
            intent.getStringExtra(EXTRA_COMMAND_SATELLITE_TELEMETRY),
        )
        activeSatelliteTelemetryObserved = false
        activeNtripRuntimeConfig = null
        activeCasterUploadSecurityPolicy = null
        routineStateBroadcastRateLimiter.reset()
        recordingHealthMonitor.reset(SystemClock.elapsedRealtime())
        ntripHandover.set(CorrectionHandoverPresentation())
        state = state.copy(
            lifecycle = RecordingLifecycleState.STARTING,
            solutionSavingFailed = false,
            errorTransferDirection = null,
            errorTransferIncident = null,
            correctionStallError = false,
            failedSolutionFiles = emptyList(),
            errorCategory = RecordingErrorCategory.NONE,
            errorSeverity = RecordingErrorSeverity.NONE,
            lastError = null,
            receiverRxBytes = 0,
            receiverBytesReceived = 0,
            rtcmFrames = 0,
            observationStorage = snapshot.config.recording.observationStorage,
            txToReceiverBytes = 0,
            correctionInputBytes = 0,
            nmeaBytes = 0,
            sessionTotalBytes = 0,
            ntripTransferred = "0 B",
            ntripRates = "n/a",
            rawRecordingActive = false,
            correctionsActive = false,
            receiverRtkStatus = "n/a",
            rtkPositionType = null,
            rtkCalculateStatus = null,
            rtkCalculateStatusDescription = null,
            receiverRtkEvidenceAtMillis = null,
            correctionInputRtcmAtMillis = null,
            rtcmDecodedAtMillis = null,
            rtcmLastMessageId = null,
            rtcmLastBaseId = null,
            correctionLastUpdatedAtMillis = null,
            um980Frequency = DEFAULT_UM980_FREQUENCY_DISPLAY,
            um980Mode = "n/a",
            ubloxFrequency = DEFAULT_UBLOX_FREQUENCY_DISPLAY,
        ).clearBestSolutionFields(
            ubloxFrequency = DEFAULT_UBLOX_FREQUENCY_DISPLAY,
        )
        broadcastState()

        lastNotificationText = recordingNotificationText(running = true, receiverRxBytes = 0, correctionInputBytes = 0)
        lastNotificationUpdateAtMillis = System.currentTimeMillis()
        try {
            publishRecordingNotification(lastNotificationText, null)
            try {
                if (!recordingChannelReady) createNotificationChannel()
                if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification(lastNotificationText),
                    AlarmForegroundPolicy.types(recordingOwnsService = true, audioEnabled = false))
                else startForeground(NOTIFICATION_ID, notification(lastNotificationText))
            } catch (failure: Exception) {
                reportOperatorDecision({ runtimeDiagnostics.report(it) }, DiagnosticCode.RECORDING_NOTIFICATION_INIT_FAILED,
                    DiagnosticSeverity.ERROR,
                    if (failure is SecurityException) DiagnosticCause.PERMISSION else DiagnosticCause.FAILED)
                throw failure
            }
            acquireWakeLock()
            beginMockSession(snapshot)
            val admitted = startupOwner.start(snapshot.sessionId,
                initialize = { lease -> initializeRecording(intent, snapshot, lease) },
                failed = ::reportStartupFailure)
            if (!admitted && running.get()) error("Receiver startup could not be scheduled.")
        } catch (error: Throwable) {
            failRecordingStart(error)
        }
    }

    private fun reportStartupFailure(lease: RecordingStartupLease, failure: Throwable) {
        val error = if (failure is ReceiverOperationCancelledException) {
            if (lease.cancellation.isCancelled || !running.get()) return
            IllegalStateException("USB receiver changed during initialization. Reconnect it and start again.", failure)
        } else failure
        retireMockSession(lease.sessionId)
        val cleanupIssues = failureCleanupIssues(error)
        val storageFailure = error as? RawRecordingStorageException
        // Retain facts before the worker releases its barrier, not in a queued UI callback.
        if (!startupOwner.retainForCleanup(lease) {
            val primary = storageFailure?.let {
                SessionWriterIssue.fromFailure(it.artifact ?: "receiver-rx.raw",
                    if (it.artifact == null || it.artifact == "receiver-rx.raw") SessionWriterIssueCategory.RAW_RX
                    else SessionWriterIssueCategory.METADATA,
                    SessionWriterIssueSeverity.FATAL, it.operation ?: "append", it)
                    .copy(message = "Recording startup storage failed.")
            }
            retainedStorageFailureReport = SessionWriterCloseReport(listOfNotNull(primary) + cleanupIssues)
            stopContext.request(if (storageFailure != null) RecordingStopReason.RAW_STORAGE_FAILURE
                else RecordingStopReason.START_FAILURE)
            if (cleanupIssues.isNotEmpty()) stopContext.request(RecordingStopReason.WRITER_CLOSE_FAILURE)
            state = state.copy(lastError = error.message ?: error.javaClass.simpleName,
                errorCategory = if (storageFailure != null || cleanupIssues.isNotEmpty()) RecordingErrorCategory.STORAGE
                    else classifyStartError(error),
                errorSeverity = RecordingErrorSeverity.FATAL)
        }) return
        startupStage(lease, "failed", error)
        if (!startupOwner.isCurrent(lease) || !running.get()) {
            runCatching { broadcastState() }
            return
        }
        val report = Runnable {
            if (startupOwner.isCurrent(lease) && running.get()) failRecordingStart(error)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) report.run() else alarmMain.post(report)
    }

    private fun requireStartup(lease: RecordingStartupLease) {
        if (!startupOwner.isCurrent(lease) || !running.get() || alarmDestroyed) throw ReceiverOperationCancelledException()
    }

    private fun startupStage(lease: RecordingStartupLease, stage: String, failure: Throwable? = null,
        operation: String? = null) {
        val attributes = ProcessDiagnosticIdentity.attributes(android.os.Process.myPid()) + mapOf(
            "sessionId" to lease.sessionId, "startupGeneration" to lease.generation.toString(),
            "stage" to stage, "stageElapsedMillis" to
                ((System.nanoTime() - lease.startedAtNanos).coerceAtLeast(0) / 1_000_000L).toString(),
        ) + failure?.let { failureDiagnosticAttributes(it, operation = operation) }.orEmpty()
        val message = "Receiver startup stage: $stage."
        runCatching { runtimeDiagnostics.record(RuntimeDiagnosticRecord(System.currentTimeMillis(),
            DiagnosticCategory.SERVICE, if (failure == null) "NOTICE" else "ERROR", message,
            attributes, code = "startup-stage"), DiagnosticLevel.MINIMAL) }
        runCatching { sessionDiagnostics?.record("startup-stage", message, if (failure == null) "INFO" else "ERROR",
            critical = true, fields = attributes) }
    }

    private fun initializeRecording(intent: Intent, snapshot: RunningSetupSnapshot, lease: RecordingStartupLease) {
        requireStartup(lease)
        val observationStorage = snapshot.config.recording.observationStorage
        val savesObservations = observationStorage == ObservationStorage.RAW
        val mock = mockSession?.takeIf { it.initial.sessionId == snapshot.sessionId }
        val firstReadRevision = usbReadFence.beforeRead()
        if (!startupOwner.publish(lease) { sessionCancellation = lease.cancellation }) return
        startupStage(lease, "accepted")
            val requestedUsb = intent.usbDevice() ?: error("No USB device supplied.")
            if (!startupOwner.publish(lease) {
                usbRecoveryNeeded.set(false)
                usbIdentity.begin(requestedUsb.deviceId).also { usbConsent.begin(it.generation) }
                usbConsent.observe(requestedUsb.deviceId)
                usbRecoveryStage = null
            }) return
            val usbManager = getSystemService(USB_SERVICE) as UsbManager
            if (!usbManager.hasPermission(requestedUsb)) {
                error("USB permission has not been granted.")
            }
            val usbPolicy = RecordingUsbOpenPolicy(snapshot.config.commandReceiverFamily, snapshot.config.nativeUbloxOnly)
            val usbDevice = usbPolicy.requireCurrent(usbManager, requestedUsb)
            initialUsbSiblings = usbManager.deviceList.values.filter {
                it.vendorId == usbDevice.vendorId && it.productId == usbDevice.productId &&
                    it.deviceId != usbDevice.deviceId
            }.map { it.deviceId }.toSet()
            val usbSerial = runCatching { usbDevice.serialNumber }.getOrNull()?.takeIf { it.isNotBlank() }
            activeUsbSerial = usbSerial

            val serialBaud = validateBaud(intent.getIntExtra(EXTRA_SERIAL_BAUD, 230400), "serial baud")
            val profileBaud = validateBaud(intent.getIntExtra(EXTRA_PROFILE_BAUD, serialBaud), "profile baud")
            val workflowUsesNtrip = intent.getBooleanExtra(EXTRA_NTRIP_ENABLED, false)
            activeReceiverFamily = recordingReceiverFamily(
                receiverProfileId = intent.getStringExtra(EXTRA_RECEIVER_PROFILE_ID),
                commandReceiverFamily = intent.getStringExtra(EXTRA_COMMAND_RECEIVER_FAMILY),
            )
            val receiverDriverId = sessionReceiverDriverId(
                receiverProfileId = intent.getStringExtra(EXTRA_RECEIVER_PROFILE_ID),
                commandReceiverFamily = intent.getStringExtra(EXTRA_COMMAND_RECEIVER_FAMILY),
            )
            val initCommands = intent.getStringArrayListExtra(EXTRA_INIT_COMMANDS).orEmpty().validatedCommands()
            val baudSwitchCommands = intent.getStringArrayListExtra(EXTRA_BAUD_SWITCH_COMMANDS).orEmpty().validatedCommands()
            val modeCommands = intent.getStringArrayListExtra(EXTRA_MODE_COMMANDS).orEmpty().validatedCommands()
            alarmSourceSelector = AlarmSourceSelector(activeReceiverFamily,
                (initCommands + baudSwitchCommands + modeCommands).any { it.trimStart().startsWith("BESTNAV", true) })
            shutdownCommands = intent.getStringArrayListExtra(EXTRA_SHUTDOWN_COMMANDS).orEmpty().validatedCommands()
            validateWorkflowModeCommandsForStart(intent.getStringExtra(EXTRA_WORKFLOW_ID), initCommands + baudSwitchCommands + modeCommands)
            validateUm980OutputFrequenciesForStart(activeReceiverFamily, initCommands + baudSwitchCommands + modeCommands)
            require(profileBaud == serialBaud || activeReceiverFamily == "um980") {
                "Only a validated UM980 profile may change receiver baud."
            }
            val baudPlan = Um980BaudTransitionPlan.build(profileBaud, serialBaud, initCommands, baudSwitchCommands, modeCommands)
            val preflight = RecordingStartPreflight.validate(
                RecordingStartPreflight.Input(
                    workflowUsesNtrip = workflowUsesNtrip,
                    usbProfileSelected = !intent.getStringExtra(EXTRA_USB_BAUD_PROFILE_ID).isNullOrBlank(),
                    usbDeviceConnected = true,
                    usbPermissionGranted = true,
                    serialDriverAvailable = AndroidUsbSerialTransport.hasUsableSerialEndpoint(usbDevice),
                    serialOpenSucceeded = true,
                    storageWritable = isStorageWritableForStart(intent),
                    ntripMountpointConfigured = !intent.getStringExtra(EXTRA_NTRIP_MOUNTPOINT).isNullOrBlank(),
                ),
            )
            if (!preflight.canStart) {
                error(preflight.message)
            }
            val usbTransport = AndroidUsbSerialTransport(
                usbManager = usbManager,
                device = usbDevice,
                options = UsbSerialOpenOptions(profileBaud),
                validateRecordingAttachment = { expected ->
                    requireStartup(lease)
                    usbPolicy.requireCurrent(usbManager, expected, usbSerial).also { requireStartup(lease) }
                },
            )
            requireStartup(lease)
            if (!startupOwner.retainForCleanup(lease) { transport = usbTransport }) return
            startupStage(lease, "receiver-open")
            runCatching { usbTransport.open() }
                .onFailure {
                    runCatching { usbTransport.close() }
                    startupStage(lease, "receiver-open", it, operation = "open-usb")
                    if (it is RecordingUsbMismatchException || it is ReceiverOperationCancelledException) throw it
                    throw IllegalStateException(UsbStartAccessDecision.openFailureMessage(), it)
                }
            if (!startupOwner.publish(lease) { transport = usbTransport }) {
                usbTransport.close()
                return
            }

            requireStartup(lease)
            startupStage(lease, "storage-open")
            val indexedCorrections = savesObservations && snapshot.config.ntrip.enabled &&
                snapshot.config.recording.recordNtripCorrectionInput
            val openedSession = openSessionWriters(intent, observationStorage, indexedCorrections) { location ->
                if (!startupOwner.publish(lease) {
                    ActiveRecordingSessionRegistry.activate(location)
                    activeSessionLocation = location
                    writerLease = SessionWriterLease(ActiveRecordingSessionRegistry.retainWriter(location))
                }) throw ReceiverOperationCancelledException()
            }
            val sessionWriters = openedSession.writers
            if (!startupOwner.retainForCleanup(lease) {
                writers = sessionWriters
                usbReadFence.publish(firstReadRevision, { running.get() }) { startupReceiverAdmitted = true }
            }) {
                sessionWriters.closeAll().issues.forEach { issue ->
                    recordRuntimeDiagnostic(DiagnosticCategory.STORAGE, issue.severity.name,
                        { "Could not close a startup session artifact." }, { writerIssueDiagnosticAttributes(issue) },
                        code = DiagnosticCode.SESSION_ARTIFACT_FAILED)
                }
                return
            }
            val startedAt = Instant.now().toString()
            val sessionUuid = snapshot.sessionId
            val metadata = SessionMetadata(
                appVersion = BuildConfig.VERSION_NAME,
                androidDeviceModel = Build.MODEL ?: "unknown",
                androidVersion = Build.VERSION.RELEASE ?: "unknown",
                receiverDriverId = receiverDriverId,
                receiverIdentification = null,
                usbVid = usbDevice.vendorId,
                usbPid = usbDevice.productId,
                baudRate = serialBaud,
                serialParameters = SerialParameters(),
                mode = sessionModeFrom(intent.getStringExtra(EXTRA_RECEIVER_ROLE)),
                startedAt = startedAt,
                stoppedAt = null,
                ntrip = ntripSessionMetadata(intent),
                antenna = AntennaMetadata(),
                sessionUuid = sessionUuid,
                linkedBaseSessionUuid = null,
                workflowId = intent.getStringExtra(EXTRA_WORKFLOW_ID),
                workflowName = intent.getStringExtra(EXTRA_WORKFLOW_NAME),
                receiverRole = intent.getStringExtra(EXTRA_RECEIVER_ROLE),
                um980ProfileId = intent.getStringExtra(EXTRA_UM980_PROFILE_ID),
                commandProfileId = intent.getStringExtra(EXTRA_COMMAND_PROFILE_ID),
                usbBaudProfileId = intent.getStringExtra(EXTRA_USB_BAUD_PROFILE_ID),
                ntripCasterProfileId = intent.getStringExtra(EXTRA_NTRIP_CASTER_PROFILE_ID),
                ntripMountpointProfileId = intent.getStringExtra(EXTRA_NTRIP_MOUNTPOINT_PROFILE_ID),
                recordingPolicyId = intent.getStringExtra(EXTRA_RECORDING_POLICY_ID),
                exportStorage = snapshot.config.recording.exportStorage.name,
                pppNmeaGgaQuality = snapshot.config.recording.pppNmeaGgaQuality,
                rtklibProfileId = intent.getStringExtra(EXTRA_RTKLIB_PROFILE_ID),
                rtklibEnabled = intent.getBooleanExtra(EXTRA_RTKLIB_ENABLED, false),
                rtklibPreset = intent.getStringExtra(EXTRA_RTKLIB_PRESET),
                rtklibSnapshotId = intent.getStringExtra(EXTRA_RTKLIB_SNAPSHOT_ID),
                rtklibRoutePlan = intent.getStringExtra(EXTRA_RTKLIB_ROUTE_PLAN),
                rtklibValidationSummary = intent.getStringExtra(EXTRA_RTKLIB_VALIDATION_SUMMARY),
                rtklibOutputNmea = intent.getBooleanExtra(EXTRA_RTKLIB_OUTPUT_NMEA, false),
                rtklibOutputPos = intent.getBooleanExtra(EXTRA_RTKLIB_OUTPUT_POS, false),
                rtklibFrequencyCount = intent.getIntExtra(
                    EXTRA_RTKLIB_FREQUENCY_COUNT,
                    RtklibConfig.DEFAULT_FREQUENCY_COUNT,
                ),
                rtklibServerCycleMillis = intent.getIntExtra(
                    EXTRA_RTKLIB_SERVER_CYCLE_MILLIS,
                    RtklibConfig.DEFAULT_SERVER_CYCLE_MILLIS,
                ),
                rtklibServerBufferBytes = intent.getIntExtra(
                    EXTRA_RTKLIB_SERVER_BUFFER_BYTES,
                    RtklibConfig.DEFAULT_SERVER_BUFFER_BYTES,
                ),
                rtklibSolutionBufferBytes = intent.getIntExtra(
                    EXTRA_RTKLIB_SOLUTION_BUFFER_BYTES,
                    RtklibConfig.DEFAULT_SOLUTION_BUFFER_BYTES,
                ),
                solutionPolicyProfileId = intent.getStringExtra(EXTRA_SOLUTION_POLICY_PROFILE_ID),
                solutionScreenPolicy = intent.getStringExtra(EXTRA_SOLUTION_SCREEN_POLICY),
                solutionMockPolicy = intent.getStringExtra(EXTRA_SOLUTION_MOCK_POLICY),
                storageProfileId = intent.getStringExtra(EXTRA_STORAGE_PROFILE_ID),
                storageKind = intent.getStringExtra(EXTRA_STORAGE_KIND),
                coordinateSource = intent.getStringExtra(EXTRA_COORDINATE_SOURCE),
                baseCoordinateId = intent.getStringExtra(EXTRA_BASE_COORDINATE_ID),
                baseCoordinateName = intent.getStringExtra(EXTRA_BASE_COORDINATE_NAME),
                baseCoordinateMethod = intent.getStringExtra(EXTRA_BASE_COORDINATE_METHOD),
                baseCasterUploadEnabled = intent.getBooleanExtra(EXTRA_BASE_CASTER_UPLOAD_ENABLED, false),
                baseCasterUploadHost = intent.getStringExtra(EXTRA_BASE_CASTER_UPLOAD_HOST),
                baseCasterUploadPort = if (intent.getBooleanExtra(EXTRA_BASE_CASTER_UPLOAD_ENABLED, false)) {
                    intent.getIntExtra(EXTRA_BASE_CASTER_UPLOAD_PORT, 2101)
                } else {
                    null
                },
                baseCasterUploadMountpoint = intent.getStringExtra(EXTRA_BASE_CASTER_UPLOAD_MOUNTPOINT),
                baseCasterUploadUsernamePresent =
                    intent.getBooleanExtra(EXTRA_BASE_CASTER_UPLOAD_USERNAME_PRESENT, false),
                baseCasterUploadSecretRef = intent.getStringExtra(EXTRA_BASE_CASTER_UPLOAD_SECRET_REF),
                baseCasterUploadFinalStatus = intent.getStringExtra(EXTRA_BASE_CASTER_UPLOAD_FINAL_STATUS),
                validationSummary = "Validated settings set ${snapshot.settingsSetId}; start revision ${snapshot.revision}",
                expectedArtifacts = intent.getStringArrayListExtra(EXTRA_EXPECTED_ARTIFACTS).orEmpty() +
                    listOfNotNull(SessionArtifactFile.CORRECTION_SEGMENTS_JSONL.fileName.takeIf { indexedCorrections }),
                observationStorage = observationStorage,
                correctionIndexVersion = 1.takeIf { indexedCorrections },
            )
            check(startupOwner.retainForCleanup(lease) { activeSessionMetadata = metadata })
            if (!startupOwner.isCurrent(lease) || !running.get() || alarmDestroyed) return
            val ownership = checkNotNull(writerLease)
            val diagnosticLease = ownership.retainDiagnostics()
            val maintenance = diagnosticMaintenance
            val essentialLog = createSessionDiagnostics(metadata.sessionUuid, sessionWriters,
                diagnosticsStore, diagnosticLease, scheduleCleanup = { maintenance.execute(it) })
            sessionDiagnostics = essentialLog
            refreshDiagnostics()
            essentialLog.record("session-created", "Session writers opened.", critical = true)
            essentialLog.record("start-accepted", "Validated recording setup accepted.", critical = true)
            essentialLog.record("logging-level", currentDiagnosticLevel().name, critical = true)
            try { sessionWriters.writeSessionJson(sessionJsonWithSetupProvenance(metadata)) }
            catch (failure: Throwable) { throw RawRecordingStorageException("Unable to write session.json.", failure,
                artifact = "session.json", operation = "write") }
            intent.getStringExtra(EXTRA_BASE_POSITION_JSON)
                ?.takeIf { it.isNotBlank() }
                ?.let { json ->
                    try { sessionWriters.writeBasePositionJson(json) }
                    catch (failure: Throwable) { throw RawRecordingStorageException("Unable to write base-position.json.", failure,
                        artifact = "base-position.json", operation = "write") }
                }
            lateinit var solutions: LiveSolutionWriters
            val mirrorLagReported = java.util.concurrent.atomic.AtomicBoolean()
            val recorder = SessionRawRecorder(
                writers = sessionWriters,
                savesObservations = savesObservations,
                recordCorrectionInput = savesObservations && intent.getBooleanExtra(EXTRA_RECORD_NTRIP_CORRECTION_INPUT, true),
                initialFlushElapsedRealtimeMillis = SystemClock.elapsedRealtime(),
                offerCorrectionMirror = { bytes ->
                    if (!solutions.offerBytes(SessionArtifactFile.CORRECTION_INPUT_RTCM3, bytes) &&
                        mirrorLagReported.compareAndSet(false, true)) {
                        essentialLog.record("correction-mirror-backpressure",
                            "Optional RTCM mirror fell behind; use the authoritative correction-input.raw.")
                        serviceDiagnostic(DiagnosticCode.CORRECTION_SIDECAR_FAILED, DiagnosticSeverity.WARNING,
                            DiagnosticCause.UNAVAILABLE, DiagnosticLevel.VERBOSE)
                    }
                },
            )
            if (snapshot.config.ntrip.enabled) recorder.enableCorrectionIngress(essentialLog)
            activeRecorder = recorder
            if (!startupOwner.retainForCleanup(lease) {
                val selected = sessionSolutionFiles(intent, savesObservations)
                val outputLease = ownership.retain()
                try {
                    solutions = LiveSolutionWriters(
                        files = selected,
                        nowMs = SystemClock::elapsedRealtime,
                        append = { file, line ->
                            sessionWriters.appendOwnedSolution(file, line)
                            if (file == SessionArtifactFile.RECEIVER_SOLUTION_NMEA) {
                                recorder.recordNmeaBytes(line.toByteArray(Charsets.US_ASCII).size)
                            }
                        },
                        flush = sessionWriters::flushSolution,
                        close = sessionWriters::closeSolution,
                        onAllClosed = outputLease::close,
                        prepare = sessionWriters::prepareSolution,
                        appendBytes = { file, bytes ->
                            when (file) {
                                SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3 -> sessionWriters.appendBaseCasterUploadRtcm(bytes)
                                SessionArtifactFile.CORRECTION_INPUT_RTCM3 -> sessionWriters.appendCorrectionMirror(bytes)
                                SessionArtifactFile.RTCM_EXTRACTED_RTCM3 -> sessionWriters.appendExtractedRtcm(bytes)
                                else -> error("Not an independently owned RTCM artifact.")
                            }
                        },
                    )
                    sessionWriters.claimSolutionStreams(selected)
                    solutionRecordingHealth = SolutionRecordingHealth(solutionOnly = !savesObservations)
                    liveSolutionWriters = solutions
                    solutions.start()
                } catch (failure: Throwable) {
                    outputLease.close()
                    throw failure
                }
            }) return
            val eventSink = SessionEventSink(essentialLog)
            activeEventSink = eventSink
            if (!startupOwner.publish(lease) { startRtklibWorkerIfEnabled(intent, solutions) }) return
            val casterUploadConfig = casterUploadRuntimeConfig(intent)
            activeCasterUploadSecurityPolicy = casterUploadConfig?.request?.policy
            val uploadController = casterUploadConfig?.let { upload ->
                lateinit var alarmOwner: BoundUploadAlarm
                val controller = NtripCasterUploadController(
                    eventSink = { event -> essentialLog.record("base-caster-upload", "Caster upload state changed.",
                        fields = mapOf("kind" to event.kind, "sourceTimestampMillis" to event.timestampMillis)) },
                    progressObserver = { progress -> postUploadAlarm(alarmOwner) {
                        alarmOwner.evidence.observe(progress, alarmOwner.generation)
                    } },
                    monotonicNanos = SystemClock::elapsedRealtimeNanos,
                )
                val request = upload.request
                alarmOwner = BoundUploadAlarm(alarmGeneration, controller, UploadTransferAlarmEvidence(
                    TransferEndpoint(request.host, request.port, request.mountpoint), SystemClock::elapsedRealtimeNanos))
                casterUploadController = controller
                boundUploadAlarm = alarmOwner
                controller
            }
            activeProfileBaud = profileBaud
            activeSerialBaud = profileBaud
            activeTargetBaud = serialBaud
            activeUsbVid = usbDevice.vendorId
            activeUsbPid = usbDevice.productId
            activeUsbOpenPolicy = usbPolicy
            solutionCandidates.clear()
            receiverSolutionReceipts.clear()
            lastUbloxNavSat = null
            ubloxFrequencyDisplay = null
            sharedNmeaGgaParser = NmeaGgaParser()
            screenSolutionPolicy = intent.solutionSourcePolicyExtra(EXTRA_SOLUTION_SCREEN_POLICY)
            val mockRead = MockAdvisoryRead(mock)
            val advisoryDelegate = buildAdvisoryFanout(
                    recorder = recorder,
                    solutions = solutions,
                    diagnostics = essentialLog,
                    eventSink = eventSink,
                    exportNmea = intent.getBooleanExtra(EXTRA_EXPORT_NMEA, true),
                    nmeaExportOptions = Um980NmeaExportOptions(
                        pppGgaQuality = intent.getIntExtra(
                            EXTRA_PPP_NMEA_GGA_QUALITY,
                            Um980NmeaExportOptions.DEFAULT_PPP_GGA_QUALITY,
                        ),
                    ),
                    exportJsonSolution = intent.getBooleanExtra(EXTRA_EXPORT_JSON_SOLUTION, true),
                    mockRead = mockRead,
                    savesObservations = savesObservations,
                )
            lateinit var asyncAdvisoryFanout: AsyncAdvisoryFanout
            if (!startupOwner.publish(lease) {
                asyncAdvisoryFanout = AsyncAdvisoryFanout(
                    delegate = { bytes ->
                        val origin = mockRead.context.origin
                        if (origin != null && origin === receiverRead && !usbRecoveryNeeded.get()) advisoryDelegate.raw.accept(bytes)
                    },
                    eventSink = eventSink,
                    elapsedMillis = SystemClock::elapsedRealtime,
                    onGap = { advisoryDelegate.raw.discardPartialFrames() },
                    onChunk = mockRead::beginChunk,
                )
                advisoryFanout = asyncAdvisoryFanout
                checkedReceiverSink = sink@{ checked ->
                    val owner = checked.lastRead.origin as? ReceiverAdvisoryRead ?: return@sink
                    if (owner !== receiverRead || !running.get() || usbRecoveryNeeded.get() ||
                        activeRecorder !== recorder) return@sink
                    owner.markFirstLiveCheck(checked.admission.rxStart)
                    if (checked.frames.isNotEmpty()) {
                        asyncAdvisoryFanout.postDecoded(checked.frames.size, checked.frames.sumOf { it.record.bytes.size }) {
                            if (owner === receiverRead && running.get() && !usbRecoveryNeeded.get() && activeRecorder === recorder) {
                                advisoryDelegate.checked(owner, checked)
                            }
                        }
                    }
                }
            }) return
            val configuredMode = Um980ModeParser.configuredMode(
                (initCommands + baudSwitchCommands + modeCommands).joinToString("\n"),
            )
            activeBaudPlan = baudPlan
            val policyFamily = activeReceiverFamily.takeIf { it == "um980" || it == "ublox" } ?: receiverDriverId
            val policy = streamPolicy(policyFamily, initCommands + baudSwitchCommands + modeCommands, metadata.mode)
            activeStreamPolicy = policy
            val commandProfileLabel = intent.getStringExtra(EXTRA_SETTINGS_COMMAND_PROFILE_NAME)
                ?: intent.getStringExtra(EXTRA_COMMAND_PROFILE_ID)
                ?: intent.getStringExtra(EXTRA_RECEIVER_PROFILE_ID)
                ?: "n/a"
            startupPublication = {
                copy(
                    running = true,
                    lifecycle = RecordingLifecycleState.RECORDING,
                    workflowLabel = intent.getStringExtra(EXTRA_WORKFLOW_NAME) ?: intent.getStringExtra(EXTRA_WORKFLOW_ID) ?: "n/a",
                    receiverLabel = commandProfileLabel,
                    storageLabel = intent.getStringExtra(EXTRA_SETTINGS_STORAGE_PROFILE_NAME)
                        ?: intent.getStringExtra(EXTRA_STORAGE_PROFILE_ID) ?: intent.getStringExtra(EXTRA_STORAGE_KIND) ?: "n/a",
                    settingsSetLabel = intent.getStringExtra(EXTRA_SETTINGS_SET_NAME) ?: "n/a",
                    settingsCommandProfileLabel = commandProfileLabel,
                    settingsBaudProfileLabel = intent.getStringExtra(EXTRA_SETTINGS_USB_BAUD_PROFILE_NAME) ?: "n/a",
                    settingsNtripCasterProfileLabel = intent.getStringExtra(EXTRA_SETTINGS_NTRIP_CASTER_PROFILE_NAME) ?: "n/a",
                    settingsRecordingOutputProfileLabel = intent.getStringExtra(EXTRA_SETTINGS_RECORDING_OUTPUT_PROFILE_NAME) ?: "n/a",
                    settingsStorageProfileLabel = intent.getStringExtra(EXTRA_SETTINGS_STORAGE_PROFILE_NAME) ?: "n/a",
                    sessionPath = openedSession.displayPath,
                    ntripState = if (workflowUsesNtrip) "Configured" else "Not configured",
                    ntripUrl = ntripDisplayUrl(intent),
                    ntripStationId = "",
                    ntripBaseLatLon = latLonDisplay(
                        intent.optionalDoubleExtra(EXTRA_NTRIP_BASE_LAT), intent.optionalDoubleExtra(EXTRA_NTRIP_BASE_LON)),
                    correctionsActive = false,
                    um980Mode = configuredMode?.let { "Commanded $it" } ?: "n/a",
                )
            }
            startupContinuation = {
                startupOwner.continueVerified(lease, continuation = {
                    if (running.get()) {
                        casterUploadConfig?.let { config ->
                            if (startupOwner.publish(lease) {
                                boundUploadAlarm?.let { postUploadAlarm(it, it.evidence::started) }
                                uploadController?.start(config)
                                state = state.copy(
                                    baseCasterUploadState = "CONNECTING",
                                    baseCasterUploadUrl = config.mountpointUrl,
                                    baseCasterUploadRetryMode = config.policy.retry.mode.name,
                                    baseCasterUploadSafetyEnabled = config.policy.safety.enabled,
                                    baseCasterUploadSafetyForced = config.policy.safety.forced,
                                    baseCasterUploadSafetyMaxBitrateKbps = config.policy.safety.maxBitrateKbps.toInt(),
                                    baseCasterUploadSafetyBitrateWindowSeconds =
                                        (config.policy.safety.bitrateWindowMillis / 1_000L).toInt(),
                                    baseCasterUploadSafetyMaxSessionUploadMb =
                                        (config.policy.safety.maxSessionUploadBytes / 1024L / 1024L).toInt(),
                                    baseCasterUploadNoDataTimeoutSeconds =
                                        (config.policy.safety.noDataTimeoutMillis / 1_000L).toInt(),
                                    baseCasterUploadStopAfterConsecutiveFailures =
                                        config.policy.retry.stopAfterConsecutiveFailures,
                                )
                            }) {
                                eventSink.recordEvent(CaptureEvent(timestamp = Instant.now().toString(),
                                    type = "base-caster-upload-started", message = "Caster upload started."))
                            }
                        }
                        if (startupOwner.publish(lease) {
                            startupUploadAdmitted = true
                            ntripRateWindowStartedAtMillis = System.currentTimeMillis()
                            ntripRateWindowCorrectionBytes = 0L
                            ntripRateWindowTxBytes = 0L
                            activeWorkflowUsesNtrip = workflowUsesNtrip
                            activeNtripSendToReceiver = intent.getBooleanExtra(EXTRA_NTRIP_SEND_TO_RECEIVER, true)
                            recordingHealthMonitor.beginCorrectionWindow(SystemClock.elapsedRealtime())
                        }) {
                            essentialLog.record("capture-started", "Receiver capture worker started.", critical = true)
                            startupStage(lease, "capture-started")
                            maybeStartNtrip(intent, recorder, lease)
                        }
                    }
                }, failed = ::reportStartupFailure)
            }
            val firstRead = newReceiverRead(recorder, policy)
            val captureRuntime = receiverCaptureRuntime(usbTransport, recorder, eventSink, asyncAdvisoryFanout, firstRead, false)
            if (!startCaptureReader(lease, recorder, captureRuntime, firstRead, firstReadRevision)) {
                firstRead.verification.close()
                return
            }
            val currentInitialization = { !lease.cancellation.isCancelled && ownsProvisional(captureRuntime, firstReadRevision) }
            if (currentInitialization()) {
                initializeProvisional(baudPlan, captureRuntime, usbTransport, firstRead, policy,
                    firstReadRevision, currentInitialization, onStage = { startupStage(lease, it) })
            }
    }

    private fun failRecordingStart(error: Throwable) {
            retireMockSession()
            activeSatelliteTelemetry = SatelliteTelemetryCapability.NONE
            activeSatelliteTelemetryObserved = false
            val startErrorCategory = if (
                captureFailureDisposition(error) == CaptureFailureDisposition.FATAL_STORAGE_STOP
            ) {
                RecordingErrorCategory.STORAGE
            } else {
                classifyStartError(error)
            }
            state = state.copy(
                running = false,
                lifecycle = RecordingLifecycleState.FAILED,
                lastError = error.message,
                errorCategory = startErrorCategory,
                errorSeverity = RecordingErrorSeverity.FATAL,
                errorTransferDirection = null,
                errorTransferIncident = null,
                correctionStallError = false,
                rawRecordingActive = false,
                correctionsActive = false,
            )
            recordRuntimeDiagnostic(
                category = state.errorCategory.toDiagnosticCategory(),
                severity = state.errorSeverity.name,
                message = { "Recording startup failed." },
                attributes = { failureDiagnosticAttributes(error) +
                    ProcessDiagnosticIdentity.attributes(android.os.Process.myPid()) },
            )
            broadcastState()
            runCatching { sessionDiagnostics?.record("start-failed", "Recording startup failed.", "FATAL", critical = true,
                fields = failureDiagnosticAttributes(error)) }
            stopRecording(sendShutdown = false, reason = RecordingStopReason.START_FAILURE)
    }

    private fun startCaptureReader(lease: RecordingStartupLease, recorder: SessionRawRecorder,
        initial: CaptureRuntime, read: ReceiverAdvisoryRead, revision: Long): Boolean {
        val worker = Thread({
            try {
                runCaptureLoopWhileActive(running::get) { captureLoop(recorder) }
            } finally {
                synchronized(captureThreadLock) {
                    if (captureThread === Thread.currentThread()) captureThread = null
                }
            }
        }, "rtkcollector-capture")
        return startupOwner.publish(lease) {
            if (!usbReadFence.publish(revision, { !usbRecoveryNeeded.get() }) {
                installProvisionalRead(initial, read, SystemClock.elapsedRealtime())
            }) read.verification.close()
            synchronized(captureThreadLock) { captureThread = worker }
            rawReaderOwnsStorage.set(true)
            worker.start()
            receiverWatch = receiverWatchdog.scheduleWithFixedDelay({
                if (!lease.cancellation.isCancelled && running.get()) {
                    runCatching { checkReceiverHealth(recorder) }.onFailure(::recordCaptureSidecarOrAdvisoryFailure)
                }
            }, 50, 50, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
    }

    private fun captureLoop(recorder: SessionRawRecorder) {
        while (running.get()) {
            if (usbRecoveryNeeded.get()) {
                val candidate = provisionalUsbRx
                val revision = usbReadFence.beforeRead()
                try {
                    synchronized(runtimeLock) {
                        if (candidate === provisionalUsbRx) candidate?.readProvisionalOnce(READ_BUFFER_BYTES)
                        recorder.flushRawIfDue(SystemClock.elapsedRealtime())
                    }
                } catch (failure: Throwable) {
                    if (!stopForFatalRawStorageFailure(failure) && candidate != null) {
                        handleCaptureReadOrRawFlushFailure(failure, recorder, revision) { provisionalUsbRx === candidate }
                    }
                    continue
                }
                updateCaptureProgress(recorder)
                if (provisionalUsbRx == null && running.get() && usbRecoveryNeeded.get()) {
                    tryReconnectUsb(recorder)
                    sessionCancellation.awaitDelay(50)
                }
                continue
            }
            val readRevision = usbReadFence.beforeRead()
            var readRuntime: CaptureRuntime? = null
            var observedRead: ReceiverAdvisoryRead? = null
            var observedTag = 0L
            usbReadFence.publish(readRevision, { running.get() && !usbRecoveryNeeded.get() }) {
                readRuntime = runtime
                observedRead = receiverRead
                observedTag = observedRead?.readTag() ?: 0L
            }
            try {
                synchronized(runtimeLock) {
                    if (observedRead != null && observedRead === receiverRead) {
                        observedRead?.verification?.proof?.sealPositionHandoff()
                        readRuntime?.readOnce(READ_BUFFER_BYTES, observedTag)
                    }
                }
            } catch (failure: Throwable) {
                if (!stopForFatalRawStorageFailure(failure) && observedRead != null) {
                    handleCaptureReadOrRawFlushFailure(failure, recorder, readRevision) { observedRead === receiverRead }
                }
                continue
            }
            val nowMillis = SystemClock.elapsedRealtime()
            try {
                synchronized(runtimeLock) {
                    recorder.flushRawIfDue(nowMillis)
                }
            } catch (failure: Throwable) {
                handleCaptureReadOrRawFlushFailure(failure, recorder)
                continue
            }
            if (!running.get()) return
            updateCaptureProgress(recorder)
        }
    }

    private fun updateCaptureProgress(recorder: SessionRawRecorder) {
        runCatching {
            val revision = usbReadFence.beforeRead()
            val transferred = bytesDisplay(recorder.correctionBytesReceived)
            usbReadFence.publish(revision, { running.get() && !sessionCancellation.isCancelled }) {
                state = state.copy(receiverRxBytes = recorder.receiverRxBytes,
                    receiverBytesReceived = recorder.admission.observedEnd(), txToReceiverBytes = recorder.txToReceiverBytes,
                    correctionInputBytes = recorder.correctionInputBytes, nmeaBytes = recorder.nmeaBytes,
                    sessionTotalBytes = writers?.totalBytesWritten ?: state.sessionTotalBytes,
                    ntripTransferred = transferred)
            }
            broadcastRoutineState()
            updateForegroundNotification()
        }.onFailure(::recordCaptureSidecarOrAdvisoryFailure)
    }

    private fun handleCaptureReadOrRawFlushFailure(failure: Throwable, recorder: SessionRawRecorder,
        revision: Long = usbReadFence.beforeRead(), current: () -> Boolean = { true }) {
        if (failure is RawRecordingStorageException) {
            usbReadFence.detached { invalidateReceiverRead() }
            if (stopForFatalRawStorageFailure(failure)) return
        }
        if (!markUsbReadLoss(revision, current, operatorFailureCause(failure))) return
        try {
            synchronized(runtimeLock) {
                recorder.flushRawNow(SystemClock.elapsedRealtime())
            }
        } catch (rawFlushFailure: Throwable) {
            if (!stopForFatalRawStorageFailure(rawFlushFailure)) {
                stopForFatalRawStorageFailure(
                    RawRecordingStorageException(
                        "Unable to flush receiver-rx.raw before USB recovery.",
                        rawFlushFailure,
                    ),
                )
            }
            return
        }
        if (!running.get()) return
        state = state.copy(
            lastError = failure.message,
            errorCategory = RecordingErrorCategory.USB,
            errorSeverity = RecordingErrorSeverity.DEGRADED,
            rawRecordingActive = false,
        )
        runCatching { broadcastState() }
        if (running.get() && !tryReconnectUsb(recorder) && running.get()) {
            sessionCancellation.awaitDelay(1_000)
        }
    }

    private fun markUsbReadLoss(revision: Long, current: () -> Boolean, cause: DiagnosticCause): Boolean =
        usbReadFence.invalidate(revision, { running.get() && !sessionCancellation.isCancelled && current() }) {
            retireProvisionalRead()
            invalidateReceiverRead()
            alarmReceiverLost.set(true)
            usbRecoveryNeeded.set(true)
            raiseReceiverLossAlarm("USB capture unavailable; reconnecting.")
            reportReceiverHealth(DiagnosticCode.USB_RX_READ_FAILED, DiagnosticSeverity.WARNING, cause,
                recoveryEvidence.current()?.number)
        }

    // Called with usbReadFence held, without session admission or controller calls.
    private fun invalidateReceiverRead() {
        val read = receiverRead
        receiverRead = null
        read?.verification?.close()
        solutionCandidates.entries.removeIf { it.key != "RTKLIB" }
        receiverSolutionReceipts.clear()
        if (read?.mockStamp?.retire() == true) dashboardPublicationEpoch.incrementAndGet()
    }

    // These assignments belong to the read fence; they never close USB or writers.
    private fun retireProvisionalRead() {
        provisionalUsbRx = null
        val read = provisionalRead
        provisionalRead = null
        read?.verification?.close()
    }

    private fun installProvisionalRead(captureRuntime: CaptureRuntime, read: ReceiverAdvisoryRead, now: Long) {
        recordingHealthMonitor.receiverReopened(now)
        provisionalRead = read
        provisionalUsbRx = captureRuntime
        usbRecoveryNeeded.set(true)
    }

    private fun ownsProvisional(captureRuntime: CaptureRuntime, revision: Long): Boolean =
        running.get() && !sessionCancellation.isCancelled && provisionalUsbRx === captureRuntime &&
            usbReadFence.beforeRead() == revision

    private fun newReceiverRead(recorder: SessionRawRecorder, policy: ReceiverStreamPolicy): ReceiverAdvisoryRead {
        val generation = physicalReadGenerations.incrementAndGet()
        val cancellation = sessionCancellation
        return ReceiverAdvisoryRead(mockSession?.newReadStamp(), generation, ReceiverHandleVerification(
            family = activeReceiverFamily, generation = generation, admission = recorder.admission,
            executor = receiverVerifier, policy = policy, elapsedMs = SystemClock::elapsedRealtime,
            delay = cancellation::awaitDelay, onCheckedRead = { checkedReceiverSink?.invoke(it) }),
            // This indexes solver provenance even when Android mock publication is disabled.
            alarmRoverReceipts = if (activeSessionMetadata?.rtklibEnabled == true)
                MockRoverEpochs.forAlarm(AlarmSettingsSnapshot.MAX_POSITION_LOSS_DELAY_MILLIS,
                    SystemClock::elapsedRealtime) else null)
    }

    private fun receiverCaptureRuntime(usb: AndroidUsbSerialTransport, recorder: SessionRawRecorder, eventSink: CaptureEventSink,
        fanout: AsyncAdvisoryFanout, read: ReceiverAdvisoryRead, replacement: Boolean): CaptureRuntime =
        CaptureRuntime(usb, recorder, eventSink,
            advisoryReadStamp = read::readTag,
            rxAdmission = recorder.admission,
            physicalReadGeneration = read.physicalGeneration,
            recordObservations = recorder.savesObservations,
            advisoryOriginBeforeRead = read::origin,
            advisoryLeaseBeforeRead = { mockSession?.accepted },
            admittedAdvisoryFanout = { bytes, admission, tag, received, origin ->
                if (read === receiverRead && !usbRecoveryNeeded.get()) {
                    receiverReply.get()?.observe(admission, bytes)
                    fanout.accept(bytes, tag, origin, received, continuityOrigin = read, admission = admission)
                }
            },
            elapsedMillis = SystemClock::elapsedRealtime,
            appendTxAudit = if (replacement) ({ bytes: ByteArray ->
                recorder.appendReconnectedTx(read.physicalGeneration, bytes)
            }) else null,
            verificationAttemptBeforeRead = read.verification::readToken,
            verificationAfterAppend = read.verification::offer)

    /** Runs on startup/reinit ownership. Capture only admits bytes to the mailboxes. */
    private fun initializeProvisional(plan: Um980BaudTransitionPlan, captureRuntime: CaptureRuntime,
        usb: AndroidUsbSerialTransport, read: ReceiverAdvisoryRead, policy: ReceiverStreamPolicy, revision: Long,
        current: () -> Boolean, replacement: UsbConnectionLease? = null,
        onStage: (String) -> Unit = {}): Boolean {
        val proof = read.verification.proof
        val recoveryAttempt = recoveryEvidence.current()
        markRecovery(RecoveryStage.ACCESS_GRANTED, attempt = recoveryAttempt, once = false)
        var attempt = try {
            provisionalStatus(revision, current, "initializing", "USB available; initializing receiver.")
            if (!configureProvisional(plan, captureRuntime, usb, proof, current) { stage ->
                onStage(stage)
                when (stage) {
                    "rate-attempt" -> markRecovery(RecoveryStage.RATE_ATTEMPT, attempt = recoveryAttempt, once = false)
                    "rate-verified" -> markRecovery(RecoveryStage.RATE_VERIFIED, attempt = recoveryAttempt, once = false)
                    "rate-inconclusive" -> markRecovery(RecoveryStage.RATE_INCONCLUSIVE, attempt = recoveryAttempt, once = false)
                }
                if (stage == "rate-verified") provisionalStatus(revision, current, stage,
                    "Receiver rate confirmed; applying profile.")
            }) {
                if (current()) retryProvisional(revision, current, "Receiver rate could not be verified; retrying.",
                    DiagnosticCode.USB_RATE_VERIFICATION_FAILED, DiagnosticCause.UNAVAILABLE)
                return false
            }
            if (!current()) return false
            val armedAt = SystemClock.elapsedRealtime()
            markRecovery(RecoveryStage.COMMANDS_COMPLETE, armedAt, recoveryAttempt, once = false)
            val attempt = proof.arm(policy)
            if (!usbReadFence.publish(revision, current) {
                read.configuredAt = armedAt
                recordingHealthMonitor.resetReceiverSilence(armedAt)
                receiverAlarmRecovery.reopened(policy.opaque, armedAt, promoted = false)
            }) return false
            provisionalStatus(revision, current, "awaiting-stream",
                "Receiver profile applied; waiting for a fresh receiver stream.")
            attempt
        } catch (failure: Throwable) {
            if (!stopForFatalRawStorageFailure(failure) && current()) {
                retryProvisional(revision, current, "Receiver initialization failed; retrying. ${failure.message.orEmpty()}",
                    DiagnosticCode.USB_RECONNECT_ATTEMPT_FAILED, operatorFailureCause(failure))
            }
            return false
        }
        var continuation: (() -> Unit)? = null
        fun install(witness: ReceiverVerificationTap.Proof) {
            val faultBoundary = maxOf(read.provisionalFaultAfterOffset, witness.checkedFaultAfter)
            read.provisionalFaultAfterOffset = faultBoundary
            val firstVerifiedAt = witness.recoveryReceivedMs(faultBoundary)
            activeSerialBaud = activeTargetBaud
            transport = usb
            runtime = captureRuntime
            read.promote()
            receiverRead = read
            receiverSolutionFramingUnavailable = false
            provisionalUsbRx = null
            provisionalRead = null
            read.verification.firstRx?.let { markRecovery(RecoveryStage.FIRST_RX, it.receivedMs, recoveryAttempt) }
            // A fault can create a new incident on this handle during initialization.
            markRecovery(RecoveryStage.FIRST_VALID_STREAM, firstVerifiedAt,
                recoveryEvidence.at(alarmGeneration, firstVerifiedAt) ?: recoveryAttempt)
            setReceiverStreamVerified(read, witness.latestReceivedMs,
                witness.positions.filter { it.frameStart >= faultBoundary }, firstVerifiedAt, startupPublication,
                promoted = true)
            sessionDiagnostics?.record("receiver-stream-verified", "Fresh expected receiver stream verified.",
                correlationId = recoveryEvidence.current()?.number?.toString())
            usbRecoveryNeeded.set(false)
            startupPublication = null
            // Claim once under the read fence; dispatch startup work outside it.
            continuation = startupContinuation
            startupContinuation = null
        }
        var installed = false
        var lostProof = false
        while (current()) {
            val (verifiedAttempt, promotionThrough) = try {
                proof.awaitPromotion(attempt, policy, { read.provisionalFaultAfterOffset }, current,
                    hasRetryWindow = { read.retryAfterFaultAt != null }) {
                    recordRuntimeDiagnostic(DiagnosticCategory.USB, "NOTICE",
                        { "Receiver stream verification lost continuity; waiting for new proof." })
                }
            } catch (failure: Throwable) {
                if (!stopForFatalRawStorageFailure(failure) && current()) {
                    retryProvisional(revision, current, "Receiver proof failed; retrying.",
                        DiagnosticCode.USB_RECONNECT_ATTEMPT_FAILED, operatorFailureCause(failure))
                }
                null
            } ?: break
            attempt = verifiedAttempt
            var waitForProof = false
            usbReadFence.publish(revision, current) {
                val deadline = read.retryAfterFaultAt
                val witness = proof.claim(verifiedAttempt, policy.silenceMs, promotionThrough,
                    read.provisionalFaultAfterOffset, keepPositionHandoff = policy.expectsPosition &&
                        receiverPositionExpected() && screenSolutionPolicy != SolutionSourcePolicy.RTKLIB_ONLY,
                    receivedBefore = deadline)
                if (witness == null) {
                    // A watchdog fault can intervene between prepare and claim.
                    // Pending work expires, but a timely receipt remains proof.
                    val now = SystemClock.elapsedRealtime()
                    waitForProof = deadline != null &&
                        read.verification.retryEvidence(read.provisionalFaultAfterOffset, deadline).keepsHandle(now, deadline)
                    lostProof = !waitForProof
                    return@publish
                }
                if (replacement == null) {
                    install(witness)
                    installed = true
                } else installed = usbIdentity.promote(replacement, replacement.deviceId) { install(witness) }
            }
            if (!waitForProof) break
        }
        if (!installed) proof.close()
        if (installed) {
            queueReceiverDashboard()
            continuation?.invoke()
        } else if (lostProof && current()) {
            retryProvisional(revision, current, "Receiver stream proof expired or was interrupted; retrying.",
                DiagnosticCode.USB_RECONNECT_ATTEMPT_FAILED, DiagnosticCause.STALE)
        }
        return installed
    }

    private fun retryProvisional(revision: Long, current: () -> Boolean, message: String,
        code: DiagnosticCode, cause: DiagnosticCause) {
        val recoveryAttempt = recoveryEvidence.current()
        if (!usbReadFence.invalidate(revision, current) {
            fenceProvisionalRetry(message)
            reportReceiverHealth(code, DiagnosticSeverity.WARNING, cause, recoveryAttempt?.number)
        }) return
        recordSessionEvent("usb-reconnect-pending", "Receiver initialization did not qualify; retrying.")
        queueReceiverDashboard()
    }

    private fun fenceProvisionalRetry(message: String) {
        retireProvisionalRead()
        usbIdentity.current()?.let { usbIdentity.deferRetry(it, SystemClock.elapsedRealtime()) }
        state = state.copy(lastError = message, errorCategory = RecordingErrorCategory.USB,
            errorSeverity = RecordingErrorSeverity.DEGRADED, rawRecordingActive = false)
    }

    private fun provisionalStatus(revision: Long, current: () -> Boolean, stage: String, message: String) {
        val attempt = recoveryEvidence.current()
        var changed = false
        usbReadFence.publish(revision, current) {
            if (usbRecoveryStage != stage && !alarmProtocolLost.get()) {
                usbRecoveryStage = stage
                state = state.copy(lastError = message, errorCategory = RecordingErrorCategory.USB,
                    errorSeverity = RecordingErrorSeverity.DEGRADED)
                changed = true
            }
        }
        if (changed) {
            if (observedDiagnosticLevel == DiagnosticLevel.DEBUG) {
                val detail = when (stage) {
                    "initializing" -> RecoveryStage.PROVISIONAL_INITIALIZING
                    "rate-verified" -> RecoveryStage.PROVISIONAL_APPLYING_PROFILE
                    "awaiting-stream" -> RecoveryStage.PROVISIONAL_AWAITING_STREAM
                    else -> null
                }
                if (detail != null && attempt != null) {
                    recoveryTimeline.mark(detail, attempt.generation, attempt.number, SystemClock.elapsedRealtime())
                }
            }
            queueReceiverDashboard()
        }
    }

    private fun publishReceiverHealth(origin: Any?, publish: () -> Unit): Boolean =
        usbReadFence.publish(usbReadFence.beforeRead(), {
            origin != null && origin === receiverRead && running.get() && !usbRecoveryNeeded.get()
        }, publish)

    private fun stopForFatalRawStorageFailure(failure: Throwable): Boolean {
        if (captureFailureDisposition(failure) != CaptureFailureDisposition.FATAL_STORAGE_STOP) return false
        val storage = failure as RawRecordingStorageException
        retainedStorageFailureReport = SessionWriterCloseReport(listOf(SessionWriterIssue.fromFailure(
            storage.artifact ?: "receiver-rx.raw", SessionWriterIssueCategory.RAW_RX, SessionWriterIssueSeverity.FATAL,
            storage.operation ?: "append", storage).copy(message = "Raw recording storage failed.")))
        state = state.copy(
            lastError = failure.message,
            errorCategory = RecordingErrorCategory.STORAGE,
            errorSeverity = RecordingErrorSeverity.FATAL,
            rawRecordingActive = false,
        )
        recordRuntimeDiagnostic(
            category = DiagnosticCategory.STORAGE,
            severity = RecordingErrorSeverity.FATAL.name,
            message = { "Raw recording storage failed." },
            attributes = { failureDiagnosticAttributes(failure) + ProcessDiagnosticIdentity.attributes(android.os.Process.myPid()) },
        )
        runCatching { sessionDiagnostics?.record("raw-storage-failed", "Raw recording storage failed.",
            "FATAL", critical = true, fields = failureDiagnosticAttributes(failure)) }
        runCatching { broadcastState() }
        stopRecording(sendShutdown = false, reason = RecordingStopReason.RAW_STORAGE_FAILURE)
        return true
    }

    private fun recordCaptureSidecarOrAdvisoryFailure(error: Throwable) {
        if (!running.get()) return
        state = state.copy(
            lastError = error.message ?: "Capture sidecar or advisory processing failed.",
            errorCategory = RecordingErrorCategory.PARSER_EXPORT,
            errorSeverity = RecordingErrorSeverity.DEGRADED,
        )
        serviceDiagnostic(DiagnosticCode.CAPTURE_ADVISORY_FAILED, DiagnosticSeverity.WARNING,
            org.rtkcollector.app.diagnostics.operatorFailureCause(error))
        runCatching { broadcastState() }
    }

    private fun tryReconnectUsb(recorder: SessionRawRecorder): Boolean {
        var failedAttempt: RecoveryEvidenceOwner.Attempt? = null
        val started = synchronized(usbReconnectLock) {
            if (!running.get() || usbReconnectThread != null) return@synchronized false
            val lease = usbIdentity.current() ?: return@synchronized false
            if (!usbIdentity.claimAttempt(lease, SystemClock.elapsedRealtime())) return@synchronized false
            val recoveryAttempt = recoveryEvidence.current()
            val worker = Thread({
                try {
                    reopenUsb(recorder, lease, recoveryAttempt)
                } finally {
                    usbIdentity.finishAttempt(lease, SystemClock.elapsedRealtime())
                    synchronized(usbReconnectLock) {
                        if (usbReconnectThread === Thread.currentThread()) usbReconnectThread = null
                    }
                }
            }, "rtkcollector-usb-reconnect").apply { isDaemon = true }
            usbReconnectThread = worker
            try {
                worker.start()
                true
            } catch (_: Throwable) {
                usbReconnectThread = null
                usbIdentity.finishAttempt(lease, SystemClock.elapsedRealtime())
                failedAttempt = recoveryAttempt
                false
            }
        }
        reportReceiverReconnectFailure(failedAttempt, DiagnosticCode.USB_RECONNECT_WORKER_FAILED,
            DiagnosticSeverity.ERROR, DiagnosticCause.UNAVAILABLE)
        return started
    }

    private fun reopenUsb(recorder: SessionRawRecorder, lease: UsbConnectionLease,
        recoveryAttempt: RecoveryEvidenceOwner.Attempt?): Boolean {
        return runUsbReconnectAttempt(running::get, { error ->
            if (error is RecordingUsbMismatchException) {
                if (usbIdentity.isCurrent(lease)) reportUsbRecoveryMismatch()
            } else if (!stopForFatalRawStorageFailure(error) && running.get()) {
                if (usbRecoveryNeeded.get()) usbRecoveryStatus("retry-after-failure",
                    "USB reinitialization failed; retrying. ${error.message ?: error.javaClass.simpleName}")
                recordSessionEvent("usb-reconnect-failed", "USB reconnect attempt failed.")
                if (error !is ReceiverOperationCancelledException) {
                    reportReceiverReconnectFailure(recoveryAttempt, DiagnosticCode.USB_RECONNECT_ATTEMPT_FAILED,
                        DiagnosticSeverity.WARNING, operatorFailureCause(error))
                }
            }
        }, attempt@{
            val vid = activeUsbVid ?: return@attempt false
            val pid = activeUsbPid ?: return@attempt false
            val usbPolicy = activeUsbOpenPolicy ?: return@attempt false
            val expectedSerial = activeUsbSerial
            val eventSink = activeEventSink ?: return@attempt false
            val fanout = advisoryFanout ?: return@attempt false
            val policy = activeStreamPolicy ?: return@attempt false
            val reconnectRevision = usbReadFence.beforeRead()
            // A detached read owner may be blocked in a native IN request.
            // Retire that handle before waiting for a replacement attachment.
            val detachedHandles = mutableListOf<AndroidUsbSerialTransport>()
            if (!usbReadFence.publish(reconnectRevision, {
                running.get() && !sessionCancellation.isCancelled && activeRecorder === recorder
            }) {
                if (usbRecoveryNeeded.get() && receiverRead == null && provisionalRead == null) {
                    transport?.let(detachedHandles::add)
                    reconnectTransport?.takeIf { it !== transport }?.let(detachedHandles::add)
                }
            }) return@attempt false
            detachedHandles.forEach { it.close() }
            val usbManager = getSystemService(USB_SERVICE) as UsbManager
            val attached = usbManager.deviceList
            val candidates = attached.values.filter { candidate ->
                candidate.vendorId == vid && candidate.productId == pid
            }
            val serials = if (expectedSerial == null) emptyMap() else candidates.associate {
                it.deviceId to if (usbManager.hasPermission(it)) runCatching { it.serialNumber }.getOrNull() else null
            }
            val id = reconnectDeviceId(lease.deviceId, initialUsbSiblings, candidates.map { it.deviceId },
                expectedSerial, serials)
            val device = candidates.singleOrNull { it.deviceId == id }
            usbConsent.observeCandidates(device?.deviceId, candidates.map { it.deviceId })
            if (device == null) {
                if (candidates.isEmpty()) {
                    // Describe a conflict at the previous path without admitting that device for recovery.
                    val replacement = transport?.deviceName?.let { attached[it] }
                    if (replacement != null && usbPolicy.mismatch(replacement) != null) reportUsbRecoveryMismatch()
                    else usbRecoveryStatus("absent", "Receiver absent; waiting for USB reconnection.",
                        DiagnosticCode.USB_RECOVERY_DEVICE_ABSENT, DiagnosticCause.ABSENT)
                } else usbRecoveryStatus("ambiguous", "Waiting for the original receiver. Disconnect other matching USB receivers.",
                    DiagnosticCode.USB_RECOVERY_DEVICE_AMBIGUOUS, DiagnosticCause.UNAVAILABLE)
                return@attempt false
            }
            if (!usbManager.hasPermission(device)) {
                if (usbConsent.denied) usbRecoveryStatus("permission-denied",
                    "USB permission denied. Reconnect the receiver to request permission again.")
                else requestRecoveryPermission(device)
                return@attempt false
            }
            usbConsent.accessAvailable()
            if (expectedSerial != null && runCatching { device.serialNumber }.getOrNull() != expectedSerial) {
                usbRecoveryStatus("wrong-device", "Waiting for the original USB receiver; serial number does not match.",
                    DiagnosticCode.USB_RECOVERY_DEVICE_MISMATCH, DiagnosticCause.INCOMPATIBLE)
                return@attempt false
            }
            usbPolicy.requireCurrent(usbManager, device, expectedSerial)
            usbRecoveryStatus("opening", "USB access available; reopening and initializing receiver.")
            run {
                    if (!running.get() || !usbIdentity.isCurrent(lease)) return@attempt false
                    val plan = checkNotNull(activeBaudPlan) { "Receiver initialization plan unavailable." }
                    if (!usbReadFence.publish(reconnectRevision, {
                        running.get() && !sessionCancellation.isCancelled &&
                            (usbRecoveryNeeded.get() || alarmReceiverLost.get() || alarmProtocolLost.get())
                    }) {
                        // A pending stall may have recovered on the old port while
                        // checking access. Fence it before actually replacing it.
                        invalidateReceiverRead()
                        usbRecoveryNeeded.set(true)
                    }) return@attempt false
                    transport?.close()
                    reconnectTransport?.close()
                    val reopenIsCurrent = {
                        running.get() && !sessionCancellation.isCancelled && usbIdentity.isCurrent(lease) &&
                            usbReadFence.beforeRead() == reconnectRevision
                    }
                    val usbTransport = AndroidUsbSerialTransport(
                        usbManager = usbManager, device = device, options = UsbSerialOpenOptions(activeProfileBaud),
                        validateRecordingAttachment = { expected ->
                            if (!reopenIsCurrent()) throw ReceiverOperationCancelledException()
                            usbPolicy.requireCurrent(usbManager, expected, expectedSerial).also {
                                if (!reopenIsCurrent()) throw ReceiverOperationCancelledException()
                            }
                        },
                    )
                    synchronized(usbReconnectLock) { reconnectTransport = usbTransport }
                    val resumedRead = newReceiverRead(recorder, policy)
                    var promoted = false
                    var assigned = false
                    fun retireCandidate() {
                        usbReadFence.publish(reconnectRevision) {
                            if (provisionalRead === resumedRead) retireProvisionalRead()
                        }
                        if (!promoted) {
                            resumedRead.verification.close()
                            usbTransport.close()
                        }
                        synchronized(usbReconnectLock) {
                            if (reconnectTransport === usbTransport) reconnectTransport = null
                        }
                    }
                    try {
                        val captureRuntime = receiverCaptureRuntime(usbTransport, recorder, eventSink, fanout, resumedRead, true)
                        val current = { reopenIsCurrent() && reconnectTransport === usbTransport }
                        captureRuntime.open()
                        check(usbReadFence.publish(reconnectRevision, current) {
                            installProvisionalRead(captureRuntime, resumedRead, SystemClock.elapsedRealtime())
                        }) { "Recording stopped during USB reconnect." }
                        val ownsAttempt = { current() && ownsProvisional(captureRuntime, reconnectRevision) }
                        val initialize: () -> Unit = {
                            try {
                                promoted = initializeProvisional(plan, captureRuntime, usbTransport, resumedRead, policy,
                                    reconnectRevision, ownsAttempt, replacement = lease.copy(deviceId = device.deviceId))
                                if (promoted) {
                                    sessionDiagnostics?.record("receiver-tx-generation",
                                        "Receiver reinitialization uses an independent TX audit.",
                                        fields = mapOf("generation" to resumedRead.physicalGeneration))
                                    recordSessionEvent("usb-reconnect-succeeded", "Fresh expected receiver stream verified.")
                                }
                            } finally { retireCandidate() }
                        }
                        check(usbReinitialization.submit(ownsAttempt, initialize)) { "USB reinitialization worker unavailable." }
                        assigned = true
                    } finally {
                        if (!assigned) retireCandidate()
                    }
            }
            true
        })
    }

    private fun maybeStartNtrip(
        intent: Intent,
        recorder: SessionRawRecorder,
        startupLease: RecordingStartupLease,
    ) {
        if (!startupOwner.isCurrent(startupLease) || !running.get()) return
        if (!intent.getBooleanExtra(EXTRA_NTRIP_ENABLED, false)) {
            if (startupOwner.publish(startupLease) {
                activeNtripRuntimeConfig = null
                state = state.copy(ntripState = "Disabled", correctionsActive = false)
            }) broadcastState()
            return
        }
        val config = ntripRuntimeConfig(intent, recorder)
        if (config == null) {
            return
        }
        startNtripController(
            config = config,
            recorder = recorder,
            sendCorrectionsToReceiver = intent.getBooleanExtra(EXTRA_NTRIP_SEND_TO_RECEIVER, true),
            startupLease = startupLease,
        )
    }

    private fun startNtripController(
        config: NtripRuntimeConfig,
        recorder: SessionRawRecorder,
        sendCorrectionsToReceiver: Boolean,
        startupLease: RecordingStartupLease? = null,
        firstProof: LiveCorrectionAttempt? = null,
        restoringCommitted: Boolean = false,
    ) {
        val configAccepted = synchronized(ntripOperationLock) {
            if (!running.get() || (startupLease != null && !startupOwner.isCurrent(startupLease))) {
                false
            } else {
                activeNtripRuntimeConfig = config
                true
            }
        }
        if (!configAccepted) return
        val recordingGeneration = alarmGeneration
        val transferEvidence = downloadTransferEvidence
        val diagnostics = downloadOperatorEvidence
        val transferWorker = downloadAlarmWorkerSequence.incrementAndGet()
        val restorationProved = AtomicBoolean(false)
        val endpoint = config.transferAlarmEndpoint()
        fun postTransfer(events: List<TransferEvidence>) {
            if (running.get() && !stopping.get() && alarmGeneration == recordingGeneration) {
                publishTransferDiagnostics(diagnostics, events)
                alarmController?.postTransfers(recordingGeneration, TransferDirection.DOWNLOAD, events)
            }
        }
        val stationBands = runCatching { ObservedStationBands.get(applicationContext) }.getOrNull()
        val ingress = checkNotNull(recorder.correctionIngress) { "Correction intake was not prepared." }
        lateinit var controller: NtripRuntimeController
        val statusDelivery = LatestNtripStatusDelivery<NtripRuntimeSnapshot>(
            schedule = { alarmMain.post(it); Unit },
            deliver = { snapshot ->
                if (running.get() && ntripController === controller && alarmGeneration == recordingGeneration &&
                    (startupLease == null || startupOwner.isCurrent(startupLease))) {
                    runCatching { handleNtripSnapshot(snapshot, recordingGeneration) }.onFailure { error ->
                        serviceDiagnostic(DiagnosticCode.DOWNLOAD_STATUS_PUBLICATION_FAILED, DiagnosticSeverity.ERROR,
                            org.rtkcollector.app.diagnostics.operatorFailureCause(error), DiagnosticLevel.VERBOSE)
                    }
                }
            },
        )
        controller = NtripRuntimeController(
            clientFactory = { runtimeConfig ->
                var extractor = Rtcm3Extractor(validateCrc = true)
                val current = { running.get() && ntripController === controller }
                val sourceRef = requireNotNull(runtimeConfig.sourceRef) { "Correction source has no recording identity." }
                val stationBandOwner = if (stationBands != null) recorder.stationBandOwner(sourceRef) else null
                var bandStream: Pair<Long, StationBandStream>? = null
                val dial = CorrectionHandoverDial(
                    sourceRef = sourceRef,
                    ingress = ingress,
                    elapsed = SystemClock::elapsedRealtime,
                    utc = System::currentTimeMillis,
                    roverEpoch = ::correctionRoverClock,
                    mayDial = runtimeConfig.authorizeDial,
                    sessionCurrent = current,
                    probeRequired = { firstProof?.needsProof() == true },
                    maxCorrectionAgeMs = NTRIP_SWITCH_MAX_CORRECTION_AGE_MILLIS,
                    commit = { generation, proof ->
                        synchronized(correctionCommitLock) {
                            if (!current() || !startCorrectionSolver(generation)) false
                            else if (proof != null) firstProof?.accept(generation, proof) == true
                            else true
                        }
                    },
                    retire = { generation ->
                        extractor = Rtcm3Extractor(validateCrc = true)
                        bandStream?.takeIf { it.first == generation }?.let {
                            runCatching { stationBands?.end(it.second) }
                            bandStream = null
                        }
                        retireCorrectionGeneration(generation)
                    },
                    deliver = { generation, bytes ->
                        current() && ingress.acceptedGeneration() == generation &&
                            routeCorrectionBytes(generation, bytes, recorder, extractor, sendCorrectionsToReceiver,
                                sourceRef, runtimeConfig.expectedStationId) { frame, at ->
                                bandStream?.takeIf { it.first == generation }?.let {
                                    stationBands?.offer(it.second, frame, at)
                                }
                            }
                    },
                    onState = { generation, status ->
                        if (current() && !stopping.get()) runCatching {
                            when (status.state) {
                                NtripConnectionState.CONNECTING ->
                                    postTransfer(transferEvidence.dialing(transferWorker, generation, SystemClock.elapsedRealtime()))
                                NtripConnectionState.STREAMING -> if (ingress.acceptedGeneration() == generation) {
                                    val at = SystemClock.elapsedRealtime()
                                    val commit = transferEvidence.committed(endpoint, transferWorker, at, generation)
                                    val restored = restoringCommitted && firstProof?.accepted() == true &&
                                        restorationProved.compareAndSet(false, true)
                                    if (commit.isNotEmpty() || restored) postTransfer(commit +
                                        transferEvidence.prerequisite(transferWorker, at, eligible = true))
                                }
                                else -> Unit
                            }
                            Unit
                        }
                        if (status.state == NtripConnectionState.STREAMING) {
                            if (stationBandOwner != null && current() && ingress.acceptedGeneration() == generation &&
                                bandStream?.first != generation
                            ) runCatching {
                                val stream = StationBandStream(stationBandOwner, runtimeConfig.expectedStationId)
                                stationBands?.begin(stream)
                                bandStream = generation to stream
                            }
                            statusDelivery.offer(NtripRuntimeSnapshot(NtripRuntimeState.STREAMING, true, true))
                        }
                    },
                    expectedStationId = runtimeConfig.expectedStationId,
                    withDialAuthority = runtimeConfig.withDialAuthority,
                    onCommitted = { generation ->
                        correctionSolver?.takeIf { it.generation == generation }?.publishCommittedSnapshot?.invoke()
                    },
                    onAcceptedPayload = { generation, at ->
                        postTransfer(transferEvidence.physical(transferWorker, generation, at, TransferEvidenceKind.PAYLOAD))
                    },
                    onPhysicalOutcome = { generation, failure, at ->
                        val rejection = when (failure) {
                            NtripFailureKind.AUTHENTICATION_FAILED -> TransferReason.AUTHENTICATION
                            NtripFailureKind.AUTHORIZATION_FAILED -> TransferReason.AUTHORIZATION
                            NtripFailureKind.TLS_FAILED -> TransferReason.TLS_VALIDATION
                            else -> null
                        }
                        if (failure != NtripFailureKind.CANCELLED &&
                            failure != NtripFailureKind.DIAL_OWNERSHIP_FAILED
                        ) postTransfer(transferEvidence.physical(transferWorker, generation, at,
                            if (rejection != null) TransferEvidenceKind.REJECTION else TransferEvidenceKind.DISCONNECT,
                            rejection ?: TransferReason.NETWORK_FAILURE,
                            TransferIncident(recordingGeneration, TransferDirection.DOWNLOAD, generation)
                                .takeUnless { firstProof?.needsProof() == true }))
                    },
                )
                DefaultNtripRuntimeClient(
                    NtripClient(
                        request = runtimeConfig.request,
                        connector = ntripConnector,
                        reconnectPolicy = NtripReconnectPolicy(maxAttempts = Int.MAX_VALUE, delayMillis = 5_000),
                        authorizeDial = runtimeConfig.authorizeDial,
                        dialLifecycle = dial,
                    ),
                    lifecycleHandlesPayload = true,
                    initialProofAccepted = firstProof?.let { { it.accepted() } },
                )
            },
            emit = { snapshot ->
                firstProof?.observe(snapshot)
                statusDelivery.offer(if (snapshot.failureAttempt != null && firstProof?.needsProof() == true)
                    snapshot.copy(failureAttempt = null) else snapshot)
            },
        )
        synchronized(ntripOperationLock) {
            if (!running.get() || activeNtripRuntimeConfig != config) return
            val start = {
                ntripController = controller
                if (firstProof == null || restoringCommitted) runCatching {
                    val at = SystemClock.elapsedRealtime()
                    val commit = transferEvidence.committed(endpoint, transferWorker, at)
                    postTransfer(if (restoringCommitted) commit else commit +
                        transferEvidence.prerequisite(transferWorker, at, eligible = true))
                }
                controller.start(config)
            }
            if (startupLease == null) start() else startupOwner.publish(startupLease, start)
        }
    }

    private fun routeCorrectionBytes(
        generation: Long,
        bytes: ByteArray,
        recorder: SessionRawRecorder,
        rtcmExtractor: Rtcm3Extractor,
        sendCorrectionsToReceiver: Boolean,
        sourceRef: String,
        expectedStationId: Int?,
        offerStationBandFrame: (org.rtkcollector.core.correction.Rtcm3Frame, Long) -> Unit,
    ): Boolean {
        val current = { running.get() && activeRecorder === recorder && recorder.correctionIngress?.acceptedGeneration() == generation }
        if (current()) {
            val healthEvents = recordingHealthMonitor.recordCorrectionBytes(
                byteCount = bytes.size,
                nowMillis = SystemClock.elapsedRealtime(),
            )
            processNtripCorrectionBytes(bytes, recorder, rtcmExtractor, generation, sourceRef, expectedStationId,
                offerStationBandFrame)
            val txOwner = runtime
            val diagnosticOwner = correctionTxDiagnostics
            val txResult = if (sendCorrectionsToReceiver) {
                runCatching {
                    val expected = txOwner ?: error("USB runtime is not available.")
                    val ownsTx = {
                        current() && !sessionCancellation.isCancelled && !usbRecoveryNeeded.get() &&
                            !alarmReceiverLost.get() && runtime === expected
                    }
                    receiverTx.forConnection(expected).run(ownsTx) {
                        expected.sendToReceiver(bytes, ownsTx)
                    }
                }
            } else {
                Result.success(Unit)
            }
            if (!current()) return true
            if (sendCorrectionsToReceiver && bytes.isNotEmpty() && txOwner != null &&
                runtime === txOwner && correctionTxDiagnostics === diagnosticOwner && !stopping.get() &&
                !usbRecoveryNeeded.get() && !alarmReceiverLost.get() && !sessionCancellation.isCancelled) {
                val failure = txResult.exceptionOrNull()
                if (failure !is ReceiverOperationCancelledException && failure !is InterruptedException) {
                    runCatching {
                        diagnosticOwner.accept(generation, failure?.let(::operatorFailureCause))
                            ?.let { runtimeDiagnostics.report(it) }
                    }
                }
            }
            ntripRateWindowCorrectionBytes += bytes.size
            if (sendCorrectionsToReceiver && txResult.isSuccess) {
                ntripRateWindowTxBytes += bytes.size
            }
            val updatedState = state.copy(
                correctionInputBytes = recorder.correctionInputBytes,
                nmeaBytes = recorder.nmeaBytes,
                sessionTotalBytes = writers?.totalBytesWritten ?: state.sessionTotalBytes,
                ntripTransferred = bytesDisplay(recorder.correctionBytesReceived),
                ntripRates = ntripRatesDisplay(),
                txToReceiverBytes = recorder.txToReceiverBytes,
                correctionsActive = txResult.isSuccess,
                lastError = if (usbRecoveryNeeded.get() || alarmReceiverLost.get()) state.lastError
                    else txResult.exceptionOrNull()?.message ?: state.lastError,
                errorCategory = if (txResult.isFailure) RecordingErrorCategory.USB else state.errorCategory,
                errorSeverity = if (txResult.isFailure) RecordingErrorSeverity.DEGRADED else state.errorSeverity,
            )
            state = updatedState
            handleRecordingHealthEvents(healthEvents)
            if (txResult.isFailure) broadcastState() else broadcastRoutineState()
            updateForegroundNotification()
            return true
        }
        return false
    }

    private fun processNtripCorrectionBytes(
        bytes: ByteArray,
        recorder: SessionRawRecorder,
        rtcmExtractor: Rtcm3Extractor,
        generation: Long,
        sourceRef: String,
        expectedStationId: Int?,
        offerStationBandFrame: (org.rtkcollector.core.correction.Rtcm3Frame, Long) -> Unit,
    ) {
        val offered = correctionSolver?.takeIf { it.generation == generation }?.worker?.offerCorrectionBytes(
            bytes = bytes,
            timestampMillis = System.currentTimeMillis(),
            sessionOffsetBytes = recorder.correctionBytesReceived,
        )
        val frames = rtcmExtractor.accept(bytes)
        val utc = System.currentTimeMillis()
        var usableObservation = false
        var latestEpoch: Long? = null
        for (frame in frames) {
            runCatching { offerStationBandFrame(frame, utc) }
            val observation = correctionObservationTime(frame, utc) ?: continue
            usableObservation = true
            val epoch = observation.epochUtcMs
            if ((expectedStationId == null || observation.stationId == expectedStationId) &&
                utc - epoch in -1_000L..NTRIP_SWITCH_MAX_CORRECTION_AGE_MILLIS &&
                epoch > (latestEpoch ?: Long.MIN_VALUE)) latestEpoch = epoch
        }
        if (latestEpoch != null) {
            recorder.correctionIngress?.rememberObservation(sourceRef, generation, latestEpoch)
        }
        if (offered?.accepted == true && usableObservation) {
            recorder.correctionIngress?.primeRover(generation) { owner, sample -> dispatchCorrectionRover(recorder, owner, sample) }
        }
        val validFrames = frames.count { it.crcValid == true }
        if (validFrames > 0) {
            recorder.countRtcmFrames(validFrames)
            state = state.withCorrectionRtcmFrames(frames, android.os.SystemClock.elapsedRealtime(), System.currentTimeMillis())
        }
        frames.forEach { frame ->
            runCatching {
                liveSolutionWriters?.offer(SessionArtifactFile.QUALITY_LIVE_JSONL,
                    """{"type":"ntrip-rtcm3-frame","payloadLength":${frame.payloadLength},"messageType":${frame.messageType ?: "null"},"crcValid":${frame.crcValid ?: "null"}}""",
                )
            }
            if (frame.crcValid != true) return@forEach
            recordSatelliteMonitorRtcmMsm(frame)
            Rtcm3ReferenceStationParser.parse(frame)?.let { state = state.withRtcmReferenceStation(it) }
        }
    }

    private fun dispatchCorrectionRover(recorder: SessionRawRecorder, generation: Long, sample: RtklibInputChunk) {
        if (!running.get() || activeRecorder !== recorder) return
        correctionSolver?.takeIf { it.generation == generation }?.worker?.offerRoverBytes(
            sample.bytes, sample.timestampMillis, sample.sessionOffsetBytes, sample.mockGeneration, sample.mockGapBefore,
        )
    }

    private fun retireCorrectionGeneration(generation: Long) {
        // This runs after the dial's last payload callback and before its worker can redial.
        val solver = synchronized(correctionCommitLock) {
            correctionSolver?.takeIf { it.generation == generation }?.worker?.also { correctionSolver = null }
        }
        if (solver != null) {
            // Same USB generation can produce fixes on either side of the base boundary.
            mockSession?.invalidateNativeSolution()
        }
        synchronized(rtklibPresentationLock) {
            dashboardPublicationEpoch.incrementAndGet()
            solutionCandidates.remove("RTKLIB")
            satelliteMonitorController.clearCorrectionSource()
            if (solver != null) {
                state = state.copy(rtklibState = "Waiting for corrections", rtklibFixClass = "n/a",
                    rtklibSolutionAgeMs = null, rtklibLatLon = "n/a", rtklibEllipsoidalHeight = "n/a",
                    rtklibAccuracyHv = "n/a")
            }
        }
        state = state.copy(correctionsActive = false, ntripStationId = "", ntripBaseLatLon = "n/a",
            ntripBaseLatDeg = null, ntripBaseLonDeg = null, baseline = "n/a",
            correctionInputRtcmAtMillis = null, correctionLastUpdatedAtMillis = null)
        if (solver != null) {
            check(tryStopRtklib(solver, RTKLIB_SHUTDOWN_WAIT_MILLIS)) { "Previous RTKLIB correction generation is still stopping." }
            synchronized(correctionCommitLock) { if (rtklibWorker === solver) rtklibWorker = null }
        }
    }

    private fun shouldExpectCorrectionBytes(): Boolean =
        running.get() &&
            activeWorkflowUsesNtrip &&
            ntripController != null &&
            state.ntripState == NtripRuntimeState.STREAMING.name

    private fun recordSatelliteMonitorRtcmMsm(frame: org.rtkcollector.core.correction.Rtcm3Frame) {
        if (!activeSatelliteTelemetry.isSupported) return
        val parsed = Rtcm3MsmParser.parse(frame)
        if (parsed.signals.isEmpty()) return
        val now = System.currentTimeMillis()
        val observations = parsed.signals.mapNotNull { signal ->
            signal.toBaseMonitorObservation(now)
        }
        if (observations.isEmpty()) return
        markSatelliteTelemetryObserved()
        listOf(SatelliteMonitorEngine.IN_DEVICE_RTK, SatelliteMonitorEngine.RTKLIB).forEach { engine ->
            satelliteMonitorController.offer(
                SatelliteMonitorInputBatch(
                    engine = engine,
                    source = SatelliteMonitorSource.BASE,
                    receivedAtEpochMillis = now,
                    observations = observations,
                ),
            )
        }
    }

    private fun offerSatelliteMonitorObservations(
        engines: Iterable<SatelliteMonitorEngine>,
        source: SatelliteMonitorSource,
        receivedAtEpochMillis: Long,
        observations: List<SatelliteSignalObservation>,
    ) {
        if (!activeSatelliteTelemetry.isSupported || observations.isEmpty()) return
        markSatelliteTelemetryObserved()
        engines.forEach { engine ->
            satelliteMonitorController.offer(
                SatelliteMonitorInputBatch(
                    engine = engine,
                    source = source,
                    receivedAtEpochMillis = receivedAtEpochMillis,
                    observations = observations,
                ),
            )
        }
    }

    private fun receiverObservationMonitorEngines(): List<SatelliteMonitorEngine> =
        listOf(SatelliteMonitorEngine.IN_DEVICE_RTK, SatelliteMonitorEngine.RTKLIB)

    private fun RtklibSatelliteUsage.toRtklibMonitorObservation(observedAtEpochMillis: Long): SatelliteSignalObservation? {
        val key = toMonitorSignalKey() ?: return null
        return SatelliteSignalObservation(
            key = key,
            source = SatelliteMonitorSource.SOLUTION,
            observedAtEpochMillis = observedAtEpochMillis,
            cn0DbHz = roverCn0DbHz,
            used = true,
        )
    }

    private fun RtklibSatelliteUsage.toMonitorSignalKey(): SatelliteSignalKey? {
        val constellation = satelliteId.firstOrNull()?.toMonitorConstellation() ?: return null
        val svid = satelliteId.drop(1).toIntOrNull() ?: return null
        if (constellation == MonitorSatelliteConstellation.UNKNOWN || svid <= 0) return null
        val band = observationCode.firstOrNull()?.toMonitorObservationBand() ?: return null
        return SatelliteSignalKey(
            constellation = constellation,
            svid = svid,
            band = band,
            signalCode = observationCode,
        )
    }

    private fun Char.toMonitorConstellation(): MonitorSatelliteConstellation =
        when (uppercaseChar()) {
            'G' -> MonitorSatelliteConstellation.GPS
            'R' -> MonitorSatelliteConstellation.GLONASS
            'E' -> MonitorSatelliteConstellation.GALILEO
            'C' -> MonitorSatelliteConstellation.BEIDOU
            'J' -> MonitorSatelliteConstellation.QZSS
            'S' -> MonitorSatelliteConstellation.SBAS
            else -> MonitorSatelliteConstellation.UNKNOWN
        }

    private fun Char.toMonitorObservationBand(): String? =
        when (this) {
            '1' -> "L1"
            '2' -> "L2"
            '3' -> "L3"
            '5' -> "L5"
            '6' -> "L6"
            '7' -> "L7"
            '8' -> "L8"
            '9' -> "L9"
            else -> null
        }

    private fun Rtcm3MsmSignal.toBaseMonitorObservation(nowEpochMillis: Long): SatelliteSignalObservation? {
        val constellation = key.constellation.toMonitorConstellation()
        val band = key.band.toSatelliteMonitorBandLabel()
        if (constellation == MonitorSatelliteConstellation.UNKNOWN) return null
        return SatelliteSignalObservation(
            key = SatelliteSignalKey(
                constellation = constellation,
                svid = key.svid,
                band = band,
                signalCode = key.signalCode,
            ),
            source = SatelliteMonitorSource.BASE,
            observedAtEpochMillis = nowEpochMillis,
            cn0DbHz = base.cn0DbHz,
            used = false,
        )
    }

    private fun RtcmSatelliteConstellation.toMonitorConstellation(): MonitorSatelliteConstellation =
        when (this) {
            RtcmSatelliteConstellation.GPS -> MonitorSatelliteConstellation.GPS
            RtcmSatelliteConstellation.GLONASS -> MonitorSatelliteConstellation.GLONASS
            RtcmSatelliteConstellation.GALILEO -> MonitorSatelliteConstellation.GALILEO
            RtcmSatelliteConstellation.BEIDOU -> MonitorSatelliteConstellation.BEIDOU
            RtcmSatelliteConstellation.QZSS -> MonitorSatelliteConstellation.QZSS
            RtcmSatelliteConstellation.SBAS -> MonitorSatelliteConstellation.SBAS
            RtcmSatelliteConstellation.UNKNOWN -> MonitorSatelliteConstellation.UNKNOWN
        }

    private fun requestNtripReconnect(config: NtripRuntimeConfig) {
        if (!running.get() || activeNtripRuntimeConfig != config) return
        if (!ntripReconnectRequested.compareAndSet(false, true)) return
        lateinit var reconnectThread: Thread
        reconnectThread = Thread(
            { runNtripReconnectCoordinator(reconnectThread) },
            "rtkcollector-ntrip-health-reconnect",
        )
        reconnectThread.isDaemon = true
        synchronized(ntripReconnectThreadLock) {
            if (!running.get()) {
                ntripReconnectRequested.set(false)
                return
            }
            ntripReconnectThread = reconnectThread
            reconnectThread.start()
        }
    }

    private fun runNtripReconnectCoordinator(coordinator: Thread) {
        var lastAttemptedConfig: NtripRuntimeConfig? = null
        var lastDeferredConfig: NtripRuntimeConfig? = null
        while (true) {
            while (running.get()) {
                val desiredConfig = activeNtripRuntimeConfig ?: break
                lastAttemptedConfig = desiredConfig
                val attempt = try {
                    attemptNtripReplacement(desiredConfig)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                } catch (error: Throwable) {
                    reportNtripReplacementFailure(error)
                    if (releaseNtripReconnectCoordinator(coordinator, desiredConfig)) return
                    lastDeferredConfig = null
                    continue
                }
                when (attempt) {
                    NtripReplacementAttempt.STARTED -> {
                        recordSessionEvent("ntrip-reconnect-requested", "Correction reconnect requested.")
                        if (releaseNtripReconnectCoordinator(coordinator, desiredConfig)) return
                        lastDeferredConfig = null
                    }
                    NtripReplacementAttempt.DEFERRED -> {
                        if (lastDeferredConfig != desiredConfig) {
                            reportNtripReplacementDeferred()
                            lastDeferredConfig = desiredConfig
                        }
                        try {
                            Thread.sleep(NTRIP_REPLACEMENT_RETRY_MILLIS)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            break
                        }
                    }
                    NtripReplacementAttempt.STALE -> {
                        lastDeferredConfig = null
                    }
                }
            }
            if (releaseNtripReconnectCoordinator(coordinator, lastAttemptedConfig)) return
            lastDeferredConfig = null
        }
    }

    private fun releaseNtripReconnectCoordinator(
        coordinator: Thread,
        handledConfig: NtripRuntimeConfig?,
    ): Boolean = synchronized(ntripReconnectThreadLock) {
        synchronized(ntripOperationLock) {
            if (ntripReconnectThread !== coordinator) {
                true
            } else {
                val desiredConfig = activeNtripRuntimeConfig
                if (running.get() && desiredConfig != null && desiredConfig != handledConfig) {
                    false
                } else {
                    ntripReconnectRequested.set(false)
                    ntripReconnectThread = null
                    true
                }
            }
        }
    }

    private fun reportNtripReplacementFailure(error: Throwable) {
        val message = error.message ?: error.javaClass.simpleName
        recordSessionEvent("ntrip-reconnect-failed", "Correction reconnect request failed.")
        serviceDiagnostic(DiagnosticCode.DOWNLOAD_REPLACEMENT_FAILED, DiagnosticSeverity.WARNING,
            org.rtkcollector.app.diagnostics.operatorFailureCause(error))
        state = state.copy(
            ntripState = NtripRuntimeState.RECONNECT_WAIT.name,
            lastError = message,
            errorCategory = RecordingErrorCategory.NTRIP,
            errorSeverity = RecordingErrorSeverity.DEGRADED,
            errorTransferDirection = TransferDirection.DOWNLOAD,
            errorTransferIncident = null,
            correctionStallError = false,
            correctionsActive = false,
        ).preservingFatalError(state)
        runCatching { broadcastState() }
        runCatching { updateForegroundNotification(force = true) }
    }

    private fun attemptNtripReplacement(config: NtripRuntimeConfig): NtripReplacementAttempt =
        synchronized(ntripOperationLock) {
            if (!running.get() || activeNtripRuntimeConfig != config) {
                return@synchronized NtripReplacementAttempt.STALE
            }
            val controller = ntripController ?: return@synchronized NtripReplacementAttempt.STALE
            if (controller.update(config, NTRIP_REPLACEMENT_WAIT_MILLIS)) {
                NtripReplacementAttempt.STARTED
            } else {
                NtripReplacementAttempt.DEFERRED
            }
        }

    private fun reportNtripReplacementDeferred() {
        val message = "NTRIP reconnect is waiting for the previous connection to stop."
        recordSessionEvent("ntrip-reconnect-deferred", message)
        serviceDiagnostic(DiagnosticCode.DOWNLOAD_REPLACEMENT_DEFERRED, DiagnosticSeverity.WARNING,
            DiagnosticCause.UNAVAILABLE, DiagnosticLevel.VERBOSE)
        state = state.copy(
            ntripState = NtripRuntimeState.RECONNECT_WAIT.name,
            correctionsActive = false,
        )
        runCatching { broadcastState() }
        runCatching { updateForegroundNotification(force = true) }
    }

    private fun handleRecordingHealthEvents(events: List<RecordingHealthEvent>) {
        events.forEach { event ->
            if (!recordingHealthMonitor.isCurrent(event)) return@forEach
            when (event) {
                is RecordingHealthEvent.ReceiverRxStalled, RecordingHealthEvent.ReceiverRxRecovered,
                is RecordingHealthEvent.ReceiverProtocolStalled, is RecordingHealthEvent.ReceiverProtocolRecovered -> Unit
                is RecordingHealthEvent.CorrectionsStalled -> {
                    val message = "NTRIP corrections produced no bytes for ${event.staleForMillis / 1000}s; reconnecting."
                    state = state.copy(
                        lastError = message,
                        errorCategory = RecordingErrorCategory.NTRIP,
                        errorSeverity = RecordingErrorSeverity.DEGRADED,
                        errorTransferDirection = TransferDirection.DOWNLOAD,
                        errorTransferIncident = null,
                        correctionStallError = true,
                        correctionsActive = false,
                    ).preservingFatalError(state)
                    recordSessionEvent("ntrip-corrections-stalled", message)
                    serviceDiagnostic(DiagnosticCode.DOWNLOAD_PAYLOAD_STALLED, DiagnosticSeverity.WARNING, DiagnosticCause.TIMEOUT)
                    activeNtripRuntimeConfig?.let(::requestNtripReconnect)
                    broadcastState()
                    updateForegroundNotification(force = true)
                }
                RecordingHealthEvent.CorrectionsRecovered -> {
                    val message = "NTRIP correction bytes resumed."
                    recordSessionEvent("ntrip-corrections-recovered", message)
                    state = state.afterCorrectionsRecovered()
                    broadcastState()
                    updateForegroundNotification(force = true)
                }
            }
        }
    }

    private fun reportReceiverStall(sessionCode: String, message: String, code: DiagnosticCode, cause: DiagnosticCause) {
        val incident = recoveryEvidence.current()?.number ?: return
        sessionDiagnostics?.record(sessionCode, message, "WARNING", correlationId = incident.toString())
        reportReceiverHealth(code, DiagnosticSeverity.WARNING, cause, incident)
    }

    private fun reportReceiverHealth(code: DiagnosticCode, severity: DiagnosticSeverity, cause: DiagnosticCause,
        incident: Long?) {
        val active = incident ?: return
        runCatching { runtimeDiagnostics.report(receiverHealthDiagnosticOwner.event(active, code, severity, cause)) }
    }

    private fun reportReceiverReconnectFailure(attempt: RecoveryEvidenceOwner.Attempt?, code: DiagnosticCode,
        severity: DiagnosticSeverity, cause: DiagnosticCause) {
        if (attempt == null) return
        // The same fence orders verified recovery and excludes failures from retired attempts.
        usbReadFence.publish(usbReadFence.beforeRead(), {
            running.get() && !stopping.get() && attempt.generation == alarmGeneration &&
                recoveryEvidence.current() === attempt && !attempt.has(RecoveryStage.FIRST_VALID_STREAM)
        }) { reportReceiverHealth(code, severity, cause, attempt.number) }
    }

    private fun receiverProtocolStallMessage(event: RecordingHealthEvent.ReceiverProtocolStalled): String =
        "Receiver bytes are arriving but no valid ${event.receiverFamily} protocol frames " +
            "were decoded for ${event.staleForMillis / 1000}s " +
            "(${event.bytesSinceLastValidFrame} bytes since last valid frame); reconnecting."

    internal fun publishReceiverProtocolStall(event: RecordingHealthEvent.ReceiverProtocolStalled) {
        // A protocol gap doesn't prove that a solution writer or other live engine stopped saving.
        alarmProtocolLost.set(true)
        state = state.copy(lastError = receiverProtocolStallMessage(event),
            errorCategory = RecordingErrorCategory.USB, errorSeverity = RecordingErrorSeverity.DEGRADED)
    }

    // Called only under the read fence with proof belonging to this physical read.
    private fun setReceiverStreamVerified(read: ReceiverAdvisoryRead, receivedAt: Long,
        proofPositions: List<ReceiverVerificationTap.Position> = emptyList(),
        firstVerifiedAt: Long = receivedAt,
        publishStartup: (RecordingServiceState.() -> RecordingServiceState)? = null,
        promoted: Boolean = false): Boolean {
        read.lastVerifiedMs = receivedAt
        val events = recordingHealthMonitor.recordValidReceiverProtocolFrame(receivedAt, activeReceiverFamily) +
            recordingHealthMonitor.confirmReceiverRead()
        val recovering = alarmReceiverLost.getAndSet(false) || alarmProtocolLost.get()
        if (promoted || recovering || events.isNotEmpty()) {
            // These are bounded journal admissions, not sink I/O. Order them with the
            // acknowledged proof so a following detach cannot change the incident.
            val incident = recoveryEvidence.current()?.number
            if (incident != null) {
                for (event in events) when (event) {
                    RecordingHealthEvent.ReceiverRxRecovered ->
                        sessionDiagnostics?.record("receiver-rx-recovered", "Fresh expected receiver stream resumed.",
                            correlationId = incident.toString())
                    is RecordingHealthEvent.ReceiverProtocolRecovered ->
                        sessionDiagnostics?.record("receiver-protocol-recovered", "Valid receiver protocol frames resumed.",
                            correlationId = incident.toString())
                    else -> Unit
                }
                reportReceiverHealth(DiagnosticCode.RECEIVER_STREAM_VERIFIED, DiagnosticSeverity.INFO,
                    DiagnosticCause.RECOVERED, incident)
            }
        }
        if (recovering) {
            alarmPositionAfter = receivedAt
            alarmSolutionEvidence = AlarmSolutionEvidence()
        }
        val positionExpected = receiverPositionExpected()
        val selected = if (positionExpected) selectCheckedPosition(proofPositions) else null
        val position = selected?.let(::acceptCheckedPosition)
        if (position?.valid == true) markRecovery(RecoveryStage.FIRST_SELECTED_FIX, position.receivedElapsedMillis)
        if (recovering) {
            alarmController?.post(AlarmCommand.CauseRecovered(alarmGeneration, RecordingAlarmEvidence.CONNECTION,
                maxOf(receivedAt, position?.receivedElapsedMillis ?: receivedAt),
                positionExpected = positionExpected, streamProofPosition = position, streamVerifiedAt = firstVerifiedAt,
                streamProofAfterLossBoundary = position != null && selected != null && selected.afterOffset >= 0 &&
                    selected.frameStart >= selected.afterOffset))
        } else if (position != null) {
            alarmController?.post(AlarmCommand.Position(alarmGeneration, position))
        }
        alarmProtocolLost.set(false)
        lastReportedReceiverFault = null
        if (recovering) read.verification.finishSameHandleRecovery()
        receiverAlarmRecovery.streamVerified(receivedAt)
        usbRecoveryStage = null
        if (read.mockStamp?.resumeAfterProof(read.readTag()) == true) dashboardPublicationEpoch.incrementAndGet()
        val verified = state.copy(rawRecordingActive = activeRecorder?.savesObservations == true).clearRecoverableUsbError()
        // A visible RECORDING lifecycle must not carry the provisional stream-wait status.
        state = publishStartup?.invoke(verified) ?: verified
        return recovering || events.isNotEmpty()
    }

    private fun selectCheckedPosition(reports: List<ReceiverVerificationTap.Position>,
        observedDeviceSources: Set<String> = emptySet()): ReceiverVerificationTap.Position? {
        if (reports.isEmpty()) return null
        val now = SystemClock.elapsedRealtime()
        val current = reports.filter {
            val receipt = it.receivedMs
            // Unknown receipt age retains source identity but cannot prove position.
            receipt == null || now - receipt in 0 until alarmSettingsSnapshot.positionLossDelayMillis
        }
        val source = alarmSourceSelector.sourceForProof(current.map { it.source } + observedDeviceSources)
        return current.firstOrNull { it.source == source }
    }

    private fun acceptCheckedPosition(report: ReceiverVerificationTap.Position): AlarmPositionEvidence? {
        val receipt = report.receivedMs ?: return null
        val candidate = report.candidate?.takeIf { alarmSourceSelector.accept(it.sourceId) } ?: return null
        return alarmSolutionEvidence.accept(candidate, alarmPositionSequence.incrementAndGet(), receipt,
            screenSolutionPolicy, alarmSettingsSnapshot.positionLossDelayMillis)
    }

    private fun deliverPromotedPosition(read: ReceiverAdvisoryRead) {
        val reports = read.verification.proof.takePositionHandoff()
        if (reports.isEmpty() || alarmReceiverLost.get() || alarmProtocolLost.get()) return
        val selected = selectCheckedPosition(reports, read.livePositionOrder.observedSources()) ?: return
        if (read.livePositionOrder.supersedes(selected) || selected.frameStart < read.provisionalFaultAfterOffset) return
        val position = acceptCheckedPosition(selected) ?: return
        if (position.valid) markRecovery(RecoveryStage.FIRST_SELECTED_FIX, position.receivedElapsedMillis)
        alarmController?.post(AlarmCommand.Position(alarmGeneration, position, orderedAfterReceiverFault = true))
    }

    private fun receiverPositionExpected(): Boolean {
        if (activeSessionMetadata?.mode == SessionMode.FIXED_BASE) return false
        val receiver = activeStreamPolicy?.expectsPosition == true
        val solver = activeSessionMetadata?.rtklibEnabled == true
        return when (screenSolutionPolicy) {
            SolutionSourcePolicy.OFF -> false
            SolutionSourcePolicy.DEVICE_INTERNAL_ONLY -> receiver
            SolutionSourcePolicy.RTKLIB_ONLY -> solver
            SolutionSourcePolicy.AUTO_BEST, SolutionSourcePolicy.RTKLIB_PREFERRED -> receiver || solver
        }
    }

    private fun checkReceiverHealth(recorder: SessionRawRecorder) {
        val policy = activeStreamPolicy ?: return
        val revision = usbReadFence.beforeRead()
        var reconnect = false
        var verifierGap = false
        var inconclusiveRetry = false
        var receiverOutputGap = false
        var receiverOutputGapOwner: ReceiverAdvisoryRead? = null
        var receiverHealthChanged = false
        val events = mutableListOf<RecordingHealthEvent>()
        val current = { running.get() && !sessionCancellation.isCancelled && activeRecorder === recorder &&
            state.errorSeverity != RecordingErrorSeverity.FATAL }
        val observed = usbReadFence.publish(revision, current) {
            val provisional = provisionalRead
            val read = provisional ?: receiverRead
            val progress = read?.verification?.progress()
            val raw = read?.verification?.latestRx
            if (read != null && raw != null && read.lastRawEnd != raw.end) {
                val recoveryFirst = read.verification.firstSameHandleRecoveryRx()
                val first = if (read.recoveryAfterOffset >= 0) recoveryFirst else read.verification.firstRx
                first?.let { markRecovery(RecoveryStage.FIRST_RX, it.receivedMs) }
                read.lastRawEnd = raw.end
                recordingHealthMonitor.noteReceiverBytes(raw.receivedMs)
                if (policy.opaque && provisional == null && alarmReceiverLost.get() && recoveryFirst != null &&
                    raw.receivedMs >= recoveryFirst.receivedMs &&
                    receiverAlarmRecovery.receiverBytes(raw.receivedMs)) {
                    markRecovery(RecoveryStage.FIRST_VALID_STREAM, raw.receivedMs)
                    receiverHealthChanged = setReceiverStreamVerified(read, raw.receivedMs) || receiverHealthChanged
                }
            }
            val now = SystemClock.elapsedRealtime()
            if (read != null && read.verification.droppedInput() && !read.gapReported) {
                read.gapReported = true
                verifierGap = true
            }
            if (provisional == null && read != null && read.verification.cannotEstablishBoundary()) {
                if (!receiverSolutionFramingUnavailable) {
                    receiverSolutionFramingUnavailable = true
                    receiverOutputGap = true
                    receiverHealthChanged = true
                }
                if (!recorder.savesObservations) receiverOutputGapOwner = read
            }
            if (read != null && progress != null) {
                if (progress.gap != read.checkedGap) {
                    recordingHealthMonitor.breakConfirmedInvalidContinuity()
                    read.checkedGap = progress.gap
                    verifierGap = verifierGap || !read.gapReported
                    read.gapReported = false
                }
            }
            if (read != null && progress != null && read.checkedEnd < progress.checkedProtocolEnd) {
                if (progress.protocolBreakEnd > read.checkedEnd) {
                    recordingHealthMonitor.breakConfirmedInvalidContinuity()
                }
                if (progress.validEnd > read.checkedEnd &&
                    progress.validStart >= read.recoveryAfterOffset &&
                    progress.validMs >= read.lastVerifiedMs && progress.validMs <= now) {
                    if (provisional == null && now - progress.validMs < policy.silenceMs) {
                        val positions = if (alarmReceiverLost.get() || alarmProtocolLost.get()) {
                            progress.recoveryPositions.filter { it.afterOffset == read.recoveryAfterOffset }
                        } else emptyList()
                        val firstVerified = progress.firstRecoveryStream?.takeIf {
                            it.afterOffset == read.recoveryAfterOffset
                        }?.receivedMs ?: progress.validMs
                        // Progress is published after the raw tap records this receipt.
                        // Re-read it before retiring the interruption's verification window.
                        read.verification.firstSameHandleRecoveryRx()?.let {
                            markRecovery(RecoveryStage.FIRST_RX, it.receivedMs)
                        }
                        markRecovery(RecoveryStage.FIRST_VALID_STREAM, firstVerified)
                        receiverHealthChanged = setReceiverStreamVerified(read, progress.validMs, positions, firstVerified) ||
                            receiverHealthChanged
                    } else {
                        // Checked bytes break corruption continuity even before promotion.
                        recordingHealthMonitor.recordCheckedReceiverProtocolBreak(progress.validMs)
                    }
                }
                val firstInvalidMs = progress.invalidSinceMs
                val invalidReceivedMs = progress.invalidReceivedMs
                if (!policy.opaque && firstInvalidMs != null && invalidReceivedMs != null) {
                    val invalid = progress.checkedProtocolEnd -
                        maxOf(read.checkedEnd, progress.validEnd, progress.invalidStart, progress.protocolBreakEnd)
                    // Idle ticks and undecoded RX cannot corroborate corruption.
                    events += recordingHealthMonitor.observeConfirmedReceiverProtocolBytes(
                        invalid.coerceIn(0, Int.MAX_VALUE.toLong()).toInt(), invalidReceivedMs,
                        caughtUp = raw != null && progress.end >= raw.end, receiverFamily = activeReceiverFamily,
                        firstInvalidMs = firstInvalidMs)
                }
                read.checkedEnd = progress.checkedProtocolEnd
            }
            if (read != null && (provisional == null || read.configuredAt != null)) {
                events += recordingHealthMonitor.recordReceiverRead(0, now, policy.silenceMs)
            }
            val protocol = events.filterIsInstance<RecordingHealthEvent.ReceiverProtocolStalled>().firstOrNull()
            val silence = events.filterIsInstance<RecordingHealthEvent.ReceiverRxStalled>().firstOrNull()
            if (protocol != null || silence != null) {
                val detail = if (protocol != null) receiverProtocolStallMessage(protocol)
                    else "USB receiver produced no bytes for ${checkNotNull(silence).staleForMillis / 1000}s; reconnecting."
                val changedToUndecodable = protocol != null && lastReportedReceiverFault != ReceiverFault.UNDECODABLE
                if (protocol != null) publishReceiverProtocolStall(protocol)
                val newLoss = !alarmReceiverLost.getAndSet(true)
                if (newLoss) raiseReceiverLossAlarm(detail, fault = if (protocol != null) ReceiverFault.UNDECODABLE
                    else ReceiverFault.DISCONNECTED)
                else if (changedToUndecodable) {
                    // This is the same interruption. Update its guidance
                    // without resetting the episode, acknowledgement, or RX window.
                    markRecovery(RecoveryStage.COMMUNICATION_FAILED, now)
                    postReceiverFault(detail, now, ReceiverFault.UNDECODABLE)
                }
                if (protocol != null) reportReceiverStall("receiver-protocol-stalled", "USB receiver stream could not be decoded.",
                    DiagnosticCode.USB_PROTOCOL_STALLED, DiagnosticCause.INVALID)
                if (silence != null) reportReceiverStall("receiver-rx-stalled", "USB receiver stopped sending bytes.",
                    DiagnosticCode.USB_RX_STALLED, DiagnosticCause.TIMEOUT)
                receiverHealthChanged = true
                state = state.copy(lastError = detail, errorCategory = RecordingErrorCategory.USB,
                    errorSeverity = RecordingErrorSeverity.DEGRADED, rawRecordingActive = false)
                if (provisional != null) {
                    // Keep undecided protocol prefixes, but never a prefix that
                    // was already in the file before a full silence interval.
                    val protocolBoundary = if (protocol != null) progress?.checkedProtocolEnd else null
                    val silenceBoundary = if (silence != null) raw?.end else null
                    provisional.provisionalFaultAfterOffset = maxOf(provisional.provisionalFaultAfterOffset,
                        protocolBoundary ?: -1L, silenceBoundary ?: -1L)
                    if (provisional.retryAfterFaultAt == null) {
                        provisional.retryAfterFaultAt = now + PROVISIONAL_FAULT_PROOF_GRACE_MS
                    }
                } else if (read != null && newLoss) {
                    read.recoveryAfterOffset = read.verification.beginSameHandleRecovery(now)
                    receiverAlarmRecovery.reopened(policy.opaque, now)
                    if (read.mockStamp?.suspendForStall(read.readTag()) == true) {
                        dashboardPublicationEpoch.incrementAndGet()
                    }
                }
            }
            val retryAt = provisional?.retryAfterFaultAt
            if (provisional != null && provisional.configuredAt != null && provisional.verification.cannotEstablishBoundary()) {
                usbReadFence.detached {
                    fenceProvisionalRetry("Receiver verification lost a frame boundary; reopening to verify the stream.")
                }
                inconclusiveRetry = true
                receiverHealthChanged = true
            } else if (provisional != null && retryAt != null) {
                val evidence = provisional.verification.retryEvidence(provisional.provisionalFaultAfterOffset, retryAt)
                if (!evidence.keepsHandle(now, retryAt)) {
                    val message = if (evidence == ProvisionalRetryEvidence.PENDING)
                        "Receiver stream proof did not complete; retrying."
                    else "No fresh receiver stream proof; retrying."
                    usbReadFence.detached { fenceProvisionalRetry(message) }
                }
            }
            if (provisional == null && read != null) deliverPromotedPosition(read)
            reconnect = provisional == null && (usbRecoveryNeeded.get() || read != null && alarmReceiverLost.get())
        }
        if (!observed || !current()) return
        if (inconclusiveRetry) {
            recordSessionEvent("usb-reconnect-pending", "Provisional receiver framing was inconclusive; retrying.")
        }
        if (receiverOutputGap) {
            recordSessionEvent("receiver-solution-framing-gap",
                "Receiver solution output is unavailable after a local verification gap.")
        }
        val receiverOutputRetry = receiverOutputGapOwner?.let {
            retryLastReceiverSolutionOutput(it, revision, current)
        } == true
        if (receiverOutputRetry) {
            recordSessionEvent("receiver-solution-retry",
                "Reopening the receiver to recover the only viable position output.")
        }
        if (verifierGap) recordRuntimeDiagnostic(DiagnosticCategory.USB, "NOTICE",
            { "Receiver stream observer lost continuity; unchecked bytes are not evidence of corruption." })
        if (receiverHealthChanged) {
            broadcastState()
            updateForegroundNotification(force = true)
        }
        if (reconnect || receiverOutputRetry) tryReconnectUsb(recorder)
        handleRecordingHealthEvents(recordingHealthMonitor.checkCorrections(SystemClock.elapsedRealtime(),
            shouldExpectCorrectionBytes()))
    }

    private fun retryLastReceiverSolutionOutput(read: ReceiverAdvisoryRead, revision: Long, current: () -> Boolean): Boolean {
        val outputs = liveSolutionWriters?.health().orEmpty()
        if (outputs.none { (file, writer) -> file.isReceiverSolution() && writer.usable }) return false
        val solverOutputUsable = outputs.any { (file, writer) ->
            writer.usable && (file == SessionArtifactFile.RTKLIB_SOLUTION_POS || file == SessionArtifactFile.RTKLIB_SOLUTION_NMEA)
        }
        // Take correction ownership before the receiver fence. Writer checks
        // stay outside both fences, and no transport is closed here.
        return synchronized(correctionCommitLock) {
            val waitingForCorrection = correctionSolverStart != null
            val solver = if (waitingForCorrection) correctionSolver?.worker else rtklibWorker
            if (solverOutputUsable && rtklibProducerCanRecover(solver?.snapshot()?.state, waitingForCorrection)) {
                return@synchronized false
            }
            usbReadFence.invalidate(revision, { current() && receiverRead === read && provisionalRead == null }) {
                invalidateReceiverRead()
                usbRecoveryNeeded.set(true)
                val now = SystemClock.elapsedRealtime()
                // A solution-only reopen needs a diagnostic incident, not a connection alarm.
                // Keep an unresolved loss incident if one already owns this recovery.
                if (recoveryEvidence.current()?.has(RecoveryStage.FIRST_VALID_STREAM) == true) {
                    recoveryEvidence.retryEpisode(now)
                }
                usbIdentity.current()?.let { usbIdentity.deferRetry(it, now) }
            }
        }
    }

    private fun recordCorrectionRoverClock(read: MockAdvisoryRead, time: MockDeviceTime?) {
        val epoch = time?.utcMillis ?: return
        val receipt = read.receiverFrameReceivedMillis ?: return
        val context = read.context
        val origin = context.origin as? ReceiverAdvisoryRead ?: return
        if (context.admission?.usbGeneration != origin.physicalGeneration) return
        publishReceiverHealth(origin) {
            val previous = origin.correctionClock
            if (previous == null || epoch > previous.utcMs && receipt >= previous.receivedElapsedMs) {
                origin.correctionClock = RoverEpoch(epoch, receipt)
            }
        }
    }

    private fun correctionRoverClock(): RoverEpoch? =
        receiverRead?.takeIf { running.get() && !usbRecoveryNeeded.get() }?.correctionClock

    private fun handleNtripSnapshot(snapshot: NtripRuntimeSnapshot, recordingGeneration: Long) {
        if (state.ntripState != snapshot.state.name) {
            recordSessionEvent("ntrip-state-changed", snapshot.state.name)
        }
        val ntripProblem = snapshot.state == NtripRuntimeState.AUTH_ERROR ||
            snapshot.state == NtripRuntimeState.TLS_ERROR || snapshot.state == NtripRuntimeState.NETWORK_ERROR
        val previous = state
        val error = snapshot.message?.takeIf {
            (ntripProblem || snapshot.state == NtripRuntimeState.RECONNECT_WAIT) && it.isNotBlank()
        }
        state = previous.copy(
            ntripState = snapshot.state.name,
            ntripTransferred = bytesDisplay(activeRecorder?.correctionBytesReceived ?: 0L),
            lastError = error ?: previous.lastError,
            errorCategory = if (error != null) RecordingErrorCategory.NTRIP else previous.errorCategory,
            errorSeverity = if (error != null) RecordingErrorSeverity.DEGRADED else previous.errorSeverity,
            errorTransferDirection = if (error != null) TransferDirection.DOWNLOAD else previous.errorTransferDirection,
            errorTransferIncident = if (error == null) previous.errorTransferIncident else
                snapshot.failureAttempt?.takeIf { it > 0 && recordingGeneration >= 0 }?.let {
                    TransferIncident(recordingGeneration, TransferDirection.DOWNLOAD, it)
                },
            correctionStallError = error == null && previous.correctionStallError,
            correctionsActive = snapshot.correctionsActive,
        ).preservingFatalError(previous)
        if (snapshot.correctionsActive) ntripHandover.updateAndGet {
            if (it.phase == CorrectionHandoverPhase.DISCONNECTED) it.copy(phase = null) else it
        }
        broadcastState()
    }

    private fun startRtklibWorkerIfEnabled(
        intent: Intent,
        solutions: LiveSolutionWriters,
    ) {
        if (!intent.getBooleanExtra(EXTRA_RTKLIB_ENABLED, false)) {
            state = state.copy(rtklibState = "Disabled")
            return
        }

        val outputNmea = intent.getBooleanExtra(EXTRA_RTKLIB_OUTPUT_NMEA, false)
        val outputPos = intent.getBooleanExtra(EXTRA_RTKLIB_OUTPUT_POS, false)
        val routePlanText = intent.getStringExtra(EXTRA_RTKLIB_ROUTE_PLAN).orEmpty()
        val config = RtklibConfig(
            routePlan = rtklibRoutePlanFromText(routePlanText),
            preset = rtklibPresetFrom(intent.getStringExtra(EXTRA_RTKLIB_PRESET)),
            receiverProfileId = intent.getStringExtra(EXTRA_RECEIVER_PROFILE_ID).orEmpty(),
            baseContextSummary = ntripDisplayUrl(intent).takeUnless { it == "n/a" } ?: "NTRIP RTCM3",
            outputNmea = outputNmea,
            outputPos = outputPos,
            maxRoverQueueBytes = intent.getIntExtra(
                EXTRA_RTKLIB_MAX_ROVER_QUEUE_BYTES,
                RtklibConfig.DEFAULT_MAX_ROVER_QUEUE_BYTES,
            ),
            maxCorrectionQueueBytes = intent.getIntExtra(
                EXTRA_RTKLIB_MAX_CORRECTION_QUEUE_BYTES,
                RtklibConfig.DEFAULT_MAX_CORRECTION_QUEUE_BYTES,
            ),
            frequencyCount = intent.getIntExtra(
                EXTRA_RTKLIB_FREQUENCY_COUNT,
                RtklibConfig.DEFAULT_FREQUENCY_COUNT,
            ),
            serverCycleMillis = intent.getIntExtra(
                EXTRA_RTKLIB_SERVER_CYCLE_MILLIS,
                RtklibConfig.DEFAULT_SERVER_CYCLE_MILLIS,
            ),
            serverBufferBytes = intent.getIntExtra(
                EXTRA_RTKLIB_SERVER_BUFFER_BYTES,
                RtklibConfig.DEFAULT_SERVER_BUFFER_BYTES,
            ),
            solutionBufferBytes = intent.getIntExtra(
                EXTRA_RTKLIB_SOLUTION_BUFFER_BYTES,
                RtklibConfig.DEFAULT_SOLUTION_BUFFER_BYTES,
            ),
        )
        val snapshotId = intent.getStringExtra(EXTRA_RTKLIB_SNAPSHOT_ID) ?: "n/a"
        fun launch(generation: Long?): Boolean {
            if (!running.get() || rtklibWorker != null) return false
            lateinit var worker: RtklibWorker
            fun ownsSolver() = running.get() && if (generation == null) rtklibWorker === worker
                else correctionSolver?.worker === worker
            fun ownsCommittedSolver() = ownsSolver() && (generation == null ||
                activeRecorder?.correctionIngress?.acceptedGeneration() == generation)
            val savingHealth = solutionRecordingHealth
            val ownerAlarmGeneration = alarmGeneration
            val ownerSolverEvidence = solverAlarmEvidence
            val workerId = solverAlarmWorkerSequence.incrementAndGet()
            val solverFailureLogged = AtomicBoolean()
            val solverOverloadLogged = AtomicBoolean()
            fun publishSolverAlarm(snapshot: RtklibEngineSnapshot) {
                if (stopping.get() || !ownsCommittedSolver() || alarmGeneration != ownerAlarmGeneration) return
                val transition = ownerSolverEvidence.observe(workerId, snapshot, savingHealth?.hasFailed() == true)
                if (transition == SolverTransition.NONE || stopping.get() || !ownsCommittedSolver()) return
                val at = SystemClock.elapsedRealtime()
                val key = RecordingAlarmEvidence.RTKLIB
                val command = if (transition == SolverTransition.FAILED)
                    AlarmCommand.CauseRaised(ownerAlarmGeneration, key, "RTKLIB processing interrupted.", at)
                else AlarmCommand.CauseRecovered(ownerAlarmGeneration, key, at,
                    announceRecovery = transition == SolverTransition.RESUMED)
                alarmController?.post(command)
            }
            fun observeCommittedPosition(receipt: RtklibSolutionReceipt) {
                if (!ownsCommittedSolver() || alarmGeneration != ownerAlarmGeneration) return
                val origin = receiverRead ?: return
                val proof = receipt.solution.mockProvenance ?: return
                val observation = origin.alarmRoverReceipts?.lookupReceipt(proof.roverEpochMillis, proof.generation) ?: return
                val candidate = RtklibSolutionCandidateMapper.toCandidate(receipt.solution, activeReceiverFamily) ?: return
                offerSelectedAlarmPosition(candidate, observation.receivedMs) {
                    val age = SystemClock.elapsedRealtime() - observation.receivedMs
                    ownsCommittedSolver() && alarmGeneration == ownerAlarmGeneration &&
                        receiverRead === origin && origin.readTag() == proof.generation && observation.valid &&
                        age in 0 until alarmSettingsSnapshot.positionLossDelayMillis &&
                        alarmRtklibEpoch.accept(receipt.solution.timestampMillis) != null
                }
            }
            fun observeIndexedRover(receipt: MockRoverEpochs.Receipt) {
                val latest = worker.latestSolutionReceipt() ?: return
                val proof = latest.solution.mockProvenance ?: return
                if (proof.generation == receipt.generation && proof.roverEpochMillis == receipt.epochMs) {
                    observeCommittedPosition(latest)
                }
            }
            fun observeCommittedSnapshot(snapshot: RtklibEngineSnapshot) {
                if (stopping.get() || !ownsCommittedSolver() || liveSolutionWriters !== solutions) return
                if (snapshot.running) worker.latestSolutionReceipt()?.let(::observeCommittedPosition)
                if (snapshot.state == RtklibEngineState.FAILED) {
                    if (solverFailureLogged.compareAndSet(false, true)) serviceDiagnostic(DiagnosticCode.RTKLIB_ENGINE_FAILED,
                        DiagnosticSeverity.ERROR, DiagnosticCause.FAILED)
                    savingHealth?.observe(solutionPaths(solutions.health(), solverRecoverable = false),
                        replacementSolverPossible = generation != null)
                }
                if ((snapshot.droppedRoverBytes > 0 || snapshot.droppedCorrectionBytes > 0) &&
                    solverOverloadLogged.compareAndSet(false, true)) {
                    serviceDiagnostic(DiagnosticCode.RTKLIB_INPUT_DEGRADED, DiagnosticSeverity.WARNING, DiagnosticCause.OVERFLOW)
                }
                publishSolverAlarm(snapshot)
            }
            worker = RtklibWorker(
                backendFactory = rtklibBackendFactory(),
                outputWriters = RtklibOutputWriters.fromCallbacks(
                    appendNmeaLine = if (outputNmea) ({ if (ownsSolver()) solutions.offer(SessionArtifactFile.RTKLIB_SOLUTION_NMEA, it) }) else null,
                    appendPosLine = if (outputPos) ({ if (ownsSolver()) solutions.offer(SessionArtifactFile.RTKLIB_SOLUTION_POS, it) }) else null,
                ),
                statusSink = { snapshot ->
                    runCatching { observeCommittedSnapshot(snapshot) }
                    if (ownsSolver()) appendRtklibStatus(solutions, snapshot, generation)
                },
                elapsedMillis = SystemClock::elapsedRealtime,
                solutionSink = ::observeCommittedPosition,
            )
            rtklibWorker = worker
            standaloneSolverObserver = if (generation == null)
                StandaloneSolverObserver(worker, ::observeCommittedSnapshot, ::observeIndexedRover) else null
            correctionSolver = generation?.let { id ->
                CorrectionSolver(id, worker, { observeCommittedSnapshot(worker.snapshot()) }, ::observeIndexedRover)
            }
            val admission = worker.startAsync(config)
            if (!admission.started && solverFailureLogged.compareAndSet(false, true)) serviceDiagnostic(
                DiagnosticCode.RTKLIB_ADMISSION_FAILED, DiagnosticSeverity.ERROR, DiagnosticCause.UNAVAILABLE)
            val snapshot = worker.snapshot()
            if (generation == null) runCatching { observeCommittedSnapshot(snapshot) }
            if (generation == null) state = state.copy(rtklibState = snapshot.state.name, rtklibRoutePlan = routePlanText,
                rtklibSnapshotId = snapshotId, rtklibLastError = snapshot.lastError ?: admission.message)
            // A solver rejection is advisory; the accepted correction can still reach a receiver.
            return true
        }
        if (intent.getBooleanExtra(EXTRA_NTRIP_ENABLED, false)) {
            correctionSolverStart = { launch(it) }
            state = state.copy(rtklibState = "Waiting for corrections", rtklibRoutePlan = routePlanText,
                rtklibSnapshotId = snapshotId)
        } else {
            launch(null)
        }
    }

    private fun startCorrectionSolver(generation: Long): Boolean =
        correctionSolverStart?.invoke(generation) ?: true

    private fun receivingRtklib(): RtklibWorker? =
        if (correctionSolverStart == null) rtklibWorker else correctionSolver?.worker

    private fun committedRtklib(): RtklibWorker? {
        if (correctionSolverStart == null) return rtklibWorker
        val solver = correctionSolver ?: return null
        return solver.worker.takeIf { activeRecorder?.correctionIngress?.acceptedGeneration() == solver.generation }
    }

    private fun recordAlarmRoverReceipt(read: MockAdvisoryRead, bytes: ByteArray) {
        val receipt = read.recordAlarmRoverReceipt(bytes) ?: return
        if (read.context.origin !== receiverRead || stopping.get() || !running.get()) return
        // Native output may precede the advisory parser. Recheck the existing
        // latest result from this lane instead of waiting on either producer.
        val observe = if (correctionSolverStart == null) standaloneSolverObserver?.observeIndexedRover
            else correctionSolver?.observeIndexedRover
        runCatching { observe?.invoke(receipt) }
    }

    private fun rtklibPresetFrom(value: String?): RtklibPreset =
        runCatching { RtklibPreset.valueOf(value.orEmpty()) }
            .getOrDefault(RtklibPreset.ROVER_KINEMATIC_RTK)

    private fun rtklibRoutePlanFromText(text: String): RtklibInputRoutePlan {
        val roverRoute = when {
            text.contains("input_ubx") -> RtklibInputRoute(
                kind = RtklibInputRouteKind.DIRECT_RTKLIB_DECODER,
                format = RtklibRoverInputFormat.UBX_RXM_RAWX_SFRBX,
                decoderId = "input_ubx",
                reason = "App start validation selected u-blox RAWX/SFRBX direct RTKLIB route.",
            )
            text.contains("input_unicore") -> RtklibInputRoute(
                kind = RtklibInputRouteKind.DIRECT_RTKLIB_DECODER,
                format = RtklibRoverInputFormat.UNICORE_OBSVMB,
                decoderId = "input_unicore",
                reason = "App start validation selected Unicore OBSVMB direct RTKLIB route.",
            )
            text.contains("rtkcollector-obsvmcmp-shim") -> RtklibInputRoute(
                kind = RtklibInputRouteKind.CONVERTER,
                format = RtklibRoverInputFormat.UNICORE_OBSVMCMPB,
                decoderId = "input_unicore",
                converterId = "rtkcollector-obsvmcmp-shim",
                reason = "App start validation selected RtkCollector OBSVMCMPB decoder shim.",
            )
            else -> RtklibInputRoute(
                kind = RtklibInputRouteKind.UNSUPPORTED,
                reason = text.ifBlank { "RTKLIB rover input route is missing." },
            )
        }
        return RtklibInputRoutePlan(
            roverInput = roverRoute,
            correctionInput = RtklibCorrectionInputRoute(
                kind = RtklibInputRouteKind.DIRECT_RTKLIB_DECODER,
                format = CorrectionFormat.RTCM3,
                decoderId = "input_rtcm3",
                reason = "NTRIP RTCM3 correction stream.",
            ),
            solutionDirection = RtklibSolutionDirection.FORWARD_ONLY,
        )
    }

    private fun ntripRuntimeConfig(intent: Intent, recorder: SessionRawRecorder): NtripRuntimeConfig? {
        return runCatching {
            val requested = correctionNtripRequestFromIntent(intent, false)
            val owner = requireNotNull(activeSetupSessionId?.let(RecordingSetupBridge::serviceDial)) {
                "The validated correction caster binding is missing. Select the source before starting again."
            }
            boundNtripConfig(owner, requested, recorder, intent.getStringExtra(EXTRA_NTRIP_STATION_ID),
                listOfNotNull(intent.getStringExtra(EXTRA_NTRIP_GGA)?.takeIf { it.isNotBlank() }))
        }.getOrElse {
            serviceDiagnostic(DiagnosticCode.DOWNLOAD_CONFIG_INVALID, DiagnosticSeverity.ERROR,
                operatorFailureCause(it), DiagnosticLevel.VERBOSE)
            state = state.copy(
                ntripState = "CONFIG_ERROR",
                correctionsActive = false,
                lastError = "NTRIP endpoint is invalid: ${it.message ?: it.javaClass.simpleName}",
                errorCategory = RecordingErrorCategory.NTRIP,
                errorSeverity = RecordingErrorSeverity.DEGRADED,
                errorTransferDirection = TransferDirection.DOWNLOAD,
                errorTransferIncident = null,
                correctionStallError = false,
            ).preservingFatalError(state)
            broadcastState()
            null
        }
    }

    private fun boundNtripConfig(owner: CasterDialSnapshot, requested: NtripRequest, recorder: SessionRawRecorder,
        stationId: String?, ggaLines: List<String>): NtripRuntimeConfig {
        val bound = owner.correctionRequest(requested.mountpoint, requested.userAgent)
        require(bound == requested.copy(mountpoint = bound.mountpoint)) { "The correction source no longer matches the committed caster." }
        val stores = ProfileStores(applicationContext)
        val authorization = { stores.ifCurrentCaster(owner.key) { true } == true }
        require(authorization()) { "The correction caster changed. Select the source again." }
        val expected = stationId?.trim()?.toIntOrNull()?.takeIf { it in 0..4095 }
        return NtripRuntimeConfig(bound, ggaLines, authorization, recorder.sourceReference(owner.key, bound.mountpoint),
            expected, withDialAuthority = { release -> stores.ifCurrentCaster(owner.key, release) == true },
            selectedCasterId = owner.key.casterId)
    }

    private fun NtripRuntimeConfig.transferAlarmEndpoint(): TransferEndpoint =
        TransferEndpoint(request.host, request.port, request.mountpoint, selectedCasterId)

    private fun casterUploadRuntimeConfig(intent: Intent): NtripCasterUploadRuntimeConfig? {
        if (!intent.getBooleanExtra(EXTRA_BASE_CASTER_UPLOAD_ENABLED, false)) {
            return null
        }
        val retryMode = when (
            intent.getStringExtra(EXTRA_BASE_CASTER_UPLOAD_RETRY_MODE)?.uppercase()
        ) {
            "FIXED" -> CoreCasterUploadRetryMode.FIXED
            else -> CoreCasterUploadRetryMode.ADAPTIVE
        }
        val policy = NtripCasterUploadPolicy(
            retry = NtripCasterUploadRetryPolicy(
                mode = retryMode,
                fixedReconnectDelayMillis = intent.getIntExtra(
                    EXTRA_BASE_CASTER_UPLOAD_FIXED_RECONNECT_DELAY_SECONDS,
                    10,
                ).coerceAtLeast(10) * 1_000L,
                adaptiveInitialDelayMillis = intent.getIntExtra(
                    EXTRA_BASE_CASTER_UPLOAD_ADAPTIVE_INITIAL_DELAY_SECONDS,
                    10,
                ).coerceAtLeast(10) * 1_000L,
                adaptiveMaxDelayMillis = intent.getIntExtra(
                    EXTRA_BASE_CASTER_UPLOAD_ADAPTIVE_MAX_DELAY_SECONDS,
                    300,
                ).coerceAtLeast(
                    intent.getIntExtra(EXTRA_BASE_CASTER_UPLOAD_ADAPTIVE_INITIAL_DELAY_SECONDS, 10)
                        .coerceAtLeast(10),
                ) * 1_000L,
                stopAfterFailuresEnabled = intent.getBooleanExtra(
                    EXTRA_BASE_CASTER_UPLOAD_STOP_AFTER_FAILURES_ENABLED,
                    true,
                ),
                stopAfterConsecutiveFailures = intent.getIntExtra(
                    EXTRA_BASE_CASTER_UPLOAD_STOP_AFTER_CONSECUTIVE_FAILURES,
                    5,
                ).coerceAtLeast(1),
            ),
            safety = NtripCasterUploadSafetyPolicy(
                enabled = intent.getBooleanExtra(EXTRA_BASE_CASTER_UPLOAD_SAFETY_RULES_ENABLED, false),
                forced = intent.getBooleanExtra(EXTRA_BASE_CASTER_UPLOAD_SAFETY_RULES_FORCED, false),
                maxBitrateKbps = intent.getIntExtra(
                    EXTRA_BASE_CASTER_UPLOAD_SAFETY_MAX_BITRATE_KBPS,
                    35,
                ).coerceAtLeast(1).toDouble(),
                bitrateWindowMillis = intent.getIntExtra(
                    EXTRA_BASE_CASTER_UPLOAD_SAFETY_BITRATE_WINDOW_SECONDS,
                    60,
                ).coerceAtLeast(1) * 1_000L,
                maxSessionUploadBytes = intent.getIntExtra(
                    EXTRA_BASE_CASTER_UPLOAD_SAFETY_MAX_SESSION_UPLOAD_MB,
                    500,
                ).coerceAtLeast(1) * 1024L * 1024L,
            ),
        )
        val uploadRequest = runCatching {
            uploadNtripRequestFromIntent(intent, false)
        }.getOrElse {
            serviceDiagnostic(DiagnosticCode.UPLOAD_CONFIG_INVALID, DiagnosticSeverity.ERROR,
                operatorFailureCause(it), DiagnosticLevel.VERBOSE)
            state = state.copy(
                lastError = it.message ?: "NTRIP caster upload request is invalid.",
                errorCategory = RecordingErrorCategory.NTRIP,
                errorSeverity = RecordingErrorSeverity.DEGRADED,
                errorTransferDirection = TransferDirection.UPLOAD,
                errorTransferIncident = null,
                correctionStallError = false,
            ).preservingFatalError(state)
            broadcastState()
            return null
        }
        return NtripCasterUploadRuntimeConfig(
            request = uploadRequest,
            policy = policy,
        )
    }

    private fun updateNtrip(intent: Intent) {
        val recorder = activeRecorder
        if (!running.get() || recorder?.correctionIngress == null || !activeWorkflowUsesNtrip) {
            rejectUnstagedSetupUpdate()
            return
        }
        when (val prepared = RecordingSetupBridge.prepareSource(intent.getStringExtra(EXTRA_SETUP_TOKEN))) {
            null -> rejectUnstagedSetupUpdate()
            SourcePreparation.InProgress -> broadcastState()
            is SourcePreparation.Terminal -> {
                lastSetupReceipt = prepared.receipt
                if (prepared.newlyRejected && !stopping.get()) {
                    serviceDiagnostic(DiagnosticCode.LIVE_SETUP_REQUEST_REJECTED, DiagnosticSeverity.WARNING,
                        DiagnosticCause.REJECTED, DiagnosticLevel.VERBOSE)
                }
                broadcastState()
            }
            is SourcePreparation.Prepared -> {
                val pending = prepared.pending
                lateinit var coordinator: Thread
                coordinator = Thread({
                    try {
                        switchCorrectionSource(pending, recorder)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        if (running.get()) rejectCorrectionSwitch(pending, "Correction source change was cancelled.")
                    } catch (_: Exception) {
                        if (running.get()) rejectCorrectionSwitch(pending, "Correction source change could not be completed.")
                    } finally {
                        synchronized(ntripReconnectThreadLock) {
                            if (ntripReconnectThread === coordinator) {
                                ntripReconnectThread = null
                                ntripReconnectRequested.set(false)
                            }
                        }
                    }
                }, "rtkcollector-ntrip-handover").apply { isDaemon = true }
                val started = synchronized(ntripReconnectThreadLock) {
                    if (!running.get() || ntripReconnectThread != null || !ntripReconnectRequested.compareAndSet(false, true)) {
                        false
                    } else {
                        ntripReconnectThread = coordinator
                        try {
                            coordinator.start()
                            true
                        } catch (_: RuntimeException) {
                            ntripReconnectThread = null
                            ntripReconnectRequested.set(false)
                            false
                        }
                    }
                }
                if (!started) rejectCorrectionSwitch(pending, "Corrections are busy; retry the source change.")
            }
        }
    }

    private fun switchCorrectionSource(pending: PendingSource, recorder: SessionRawRecorder) {
        val sessionId = pending.request.sessionId
        fun current() = running.get() && !stopping.get() && activeSetupSessionId == sessionId && activeRecorder === recorder
        val owner = pending.dial
        val candidate = runCatching {
            require(current() && owner != null)
            val requested = correctionNtripRequestFromIntent(authorizedNtripUpdateIntent(pending.candidate), false)
            boundNtripConfig(owner, requested, recorder, pending.candidate.config.ntrip.stationId, emptyList())
        }.getOrNull()
        if (candidate == null) {
            if (current()) rejectCorrectionSwitch(pending, "The committed correction caster changed or is unavailable.")
            return
        }
        val previous = activeNtripRuntimeConfig
        fun retire(): Boolean {
            val old = ntripController ?: return true
            if (!old.stop(NTRIP_RECONNECT_SHUTDOWN_WAIT_MILLIS)) return false
            synchronized(ntripOperationLock) { if (ntripController === old) ntripController = null }
            return recorder.correctionIngress?.readyForConnection() == true && rtklibWorker == null
        }
        fun displayPhase(phase: CorrectionHandoverPhase, message: String) {
            if (!current()) return
            state = state.copy(correctionsActive = false)
            ntripHandover.set(CorrectionHandoverPresentation(message, phase != CorrectionHandoverPhase.DISCONNECTED, phase))
            broadcastState()
        }
        if (!current() || !candidate.authorizeDial()) {
            if (current()) rejectCorrectionSwitch(pending, "The committed correction caster changed before switching.")
            return
        }
        val pauseGeneration = alarmGeneration
        val pausedProducer = downloadTransferEvidence
        val pausedWorker = downloadAlarmWorkerSequence.get()
        fun plannedWait(eligible: Boolean) {
            if (current() && pauseGeneration == alarmGeneration) runCatching {
                val at = SystemClock.elapsedRealtime()
                val events = if (!eligible) pausedProducer.prerequisite(pausedWorker, at, eligible = false)
                else previous?.let {
                    pausedProducer.readyIfSelected(it.transferAlarmEndpoint(), at)
                }.orEmpty()
                alarmController?.postTransfers(pauseGeneration, TransferDirection.DOWNLOAD, events)
            }
        }
        plannedWait(eligible = false)
        try {
            displayPhase(CorrectionHandoverPhase.PREVIOUS, "Previous: ${previous?.request?.mountpoint ?: "not connected"}")
            if (!retire()) {
                rejectCorrectionSwitch(pending, "Previous correction connection is still stopping; no replacement was opened.")
                return
            }
            if (!current()) return
            displayPhase(CorrectionHandoverPhase.CHECKING, "Checking ${candidate.request.mountpoint}")
            var published: SetupBridgeReceipt? = null
            val attempt = LiveCorrectionAttempt { generation, _ ->
                if (!current()) false
                else {
                    val receipt = RecordingSetupBridge.commitSource(pending, generation)
                    if (receipt?.accepted != true) false
                    else {
                        published = receipt
                        latestAcceptedSetupState = RecordingSetupBridge.current()
                        state = state.copy(ntripUrl = ntripDisplayUrl(candidate))
                        ntripHandover.set(CorrectionHandoverPresentation())
                        true
                    }
                }
            }
            startNtripController(candidate, recorder, activeNtripSendToReceiver, firstProof = attempt)
            if (attempt.await(CorrectionProbe.TIMEOUT_MS) || attempt.cancelAndCheckAccepted()) {
                val receipt = checkNotNull(published)
                if (current()) {
                    coordinateAveragingController.onNtripSourceChanged(candidate.request.host, candidate.request.mountpoint)
                    persistAcceptedCorrectionChoice(pending, receipt)
                    lastSetupReceipt = receipt
                    recordSessionEvent("ntrip-config-updated", "Correction source accepted after stream proof.")
                    broadcastState()
                }
                return
            }
            if (!current()) return
            if (!retire()) {
                rejectCorrectionSwitch(pending, "The rejected connection did not close; no restoration socket was opened.",
                    proofFailed = true)
                return
            }
            var mayRecoverPrevious = false
            if (previous != null && previous.authorizeDial() && current()) {
                displayPhase(CorrectionHandoverPhase.RESTORING, "Restoring ${previous.request.mountpoint}")
                val restoration = LiveCorrectionAttempt { _, _ ->
                    if (!current()) false else {
                        ntripHandover.updateAndGet { it.copy(message = "Restored ${previous.request.mountpoint}", phase = null) }
                        true
                    }
                }
                startNtripController(previous, recorder, activeNtripSendToReceiver, firstProof = restoration,
                    restoringCommitted = true)
                if (restoration.await(CorrectionProbe.TIMEOUT_MS) || restoration.cancelAndCheckAccepted()) {
                    rejectCorrectionSwitch(pending, "New source did not prove usable; previous source restored.",
                        restored = true, proofFailed = true)
                    return
                }
                if (!current()) return
                if (!retire()) {
                    rejectCorrectionSwitch(pending, "Previous source could not be restored; its connection is still closing.",
                        proofFailed = true)
                    return
                }
                mayRecoverPrevious = restoration.permitsOrdinaryRecovery()
            }
            if (!current()) return
            // Keep the accepted selection in the setup bridge, but don't schedule another dial with rejected credentials.
            val recoveryConfig = previous?.takeIf { mayRecoverPrevious && it.authorizeDial() }
            synchronized(ntripOperationLock) { activeNtripRuntimeConfig = recoveryConfig }
            displayPhase(CorrectionHandoverPhase.DISCONNECTED, "Previous source could not be restored.")
            rejectCorrectionSwitch(pending, "New source was not accepted and previous source is disconnected.",
                proofFailed = true)
            if (recoveryConfig != null && current()) {
                // Recover only the last accepted source, with the ordinary runtime retry policy.
                if (Thread.currentThread().isInterrupted) return
                Thread.sleep(5_000)
                if (current() && recoveryConfig.authorizeDial()) startNtripController(recoveryConfig, recorder, activeNtripSendToReceiver)
            }
        } finally {
            plannedWait(eligible = true)
        }
    }

    private fun rejectCorrectionSwitch(pending: PendingSource, reason: String, restored: Boolean = false,
        proofFailed: Boolean = false) {
        if (!running.get() || activeSetupSessionId != pending.request.sessionId) return
        lastSetupReceipt = RecordingSetupBridge.rejectSource(pending, reason) ?: return
        if (!stopping.get()) {
            serviceDiagnostic(if (proofFailed) DiagnosticCode.DOWNLOAD_SWITCH_PROOF_FAILED
                else DiagnosticCode.LIVE_SETUP_REQUEST_REJECTED, DiagnosticSeverity.WARNING,
                DiagnosticCause.REJECTED, DiagnosticLevel.VERBOSE)
        }
        ntripHandover.updateAndGet {
            CorrectionHandoverPresentation(reason, phase = if (restored || state.correctionsActive || it.phase == null) null
                else CorrectionHandoverPhase.DISCONNECTED)
        }
        broadcastState()
    }

    private fun persistAcceptedCorrectionChoice(pending: PendingSource, receipt: SetupBridgeReceipt) {
        runCatching {
            val store = ProfileStores(applicationContext)
            val settingsId = pending.candidate.settingsSetId
            val key = ActiveSetupOptionKey.NTRIP_MOUNTPOINT
            val revision = requireNotNull(pending.dial).key
            val consumed = requireNotNull(store.ifCurrentCaster(revision) {
                if (pending.selection.profileId != null) {
                    require(store.ntripMountpointProfiles().singleOrNull { it.id == pending.source.id } == pending.source)
                }
                val set = store.settingsSets().single { it.id == settingsId }
                val choices = store.activeSelections(set).choose(set, key, pending.selection)
                store.savePublishedLiveSelections(choices, key, receipt.selectionRevision)
            })
            RecordingSetupBridge.consumePublishedSelections(receipt, consumed)
        }.onFailure {
            recordSessionEvent("ntrip-next-selection-not-updated", "The current source changed; the next recording keeps its existing choice.")
            serviceDiagnostic(DiagnosticCode.LIVE_SETUP_NEXT_CHOICE_UNCHANGED, DiagnosticSeverity.WARNING,
                operatorFailureCause(it), DiagnosticLevel.VERBOSE)
        }
    }

    private fun updateMockLocation(intent: Intent) {
        val nextMockExtras = readMockExtrasPolicy()
        val receipt = RecordingSetupBridge.acceptMock(intent.getStringExtra(EXTRA_SETUP_TOKEN)) { snapshot ->
            synchronized(mockAdmissionLock) {
                val session = mockSession
                val accepted = session?.accepted
                val admitted = running.get() && !stopping.get() && !alarmDestroyed &&
                    state.lifecycle == RecordingLifecycleState.RECORDING &&
                    session?.initial?.sessionId == snapshot.sessionId && session.admit(
                        snapshot.mockRequest(accepted?.takeIf { it.enabled }?.omitSatelliteExtras ?: nextMockExtras),
                    )
                if (admitted) dashboardPublicationEpoch.incrementAndGet()
                admitted
            }
        }
        lastSetupReceipt = receipt
        if (receipt?.accepted == true) latestAcceptedSetupState = RecordingSetupBridge.current()
        broadcastState()
    }

    private fun readMockExtrasPolicy(): Boolean =
        runCatching { org.rtkcollector.app.settings.MockExtrasSettings(this).shouldOmit() }
            .getOrElse { org.rtkcollector.app.settings.omitSatelliteExtras(Build.MANUFACTURER.orEmpty(), Build.VERSION.SDK_INT, null) }

    private fun beginMockSession(snapshot: RunningSetupSnapshot) {
        val request = snapshot.mockRequest(readMockExtrasPolicy())
        val observerUnavailable = synchronized(mockAdmissionLock) {
            if (!running.get() || stopping.get() || alarmDestroyed) return
            dashboardPublicationEpoch.incrementAndGet()
            val controller = mockGps
            mockSession = RecordingMockSession(
                request, snapshot.config.solutionPolicy.mockPolicy, snapshot.config.rtklib.enabled,
                controller, SystemClock::elapsedRealtime,
            ).also { it.admit(request) }
            request.enabled && controller == null
        }
        // A missing observer cannot report the unavailable state it normally owns.
        if (observerUnavailable) {
            serviceDiagnostic(DiagnosticCode.MOCK_PROVIDER_UNAVAILABLE, DiagnosticSeverity.WARNING,
                DiagnosticCause.UNAVAILABLE, DiagnosticLevel.VERBOSE)
        }
    }

    private fun retireMockSession(expectedSessionId: String? = null) = synchronized(mockAdmissionLock) {
        mockSession?.takeIf { expectedSessionId == null || it.initial.sessionId == expectedSessionId }?.let {
            dashboardPublicationEpoch.incrementAndGet()
            it.retire()
            mockSession = null
        }
    }

    private fun observeMockGps() {
        if (alarmDestroyed) return
        val epoch = dashboardPublicationEpoch.get()
        val session = mockSession
        val request = session?.accepted
        val generation = session?.feed?.generation()
        if (request?.enabled == true) {
            session.refreshNative(activeReceiverFamily, ::receivingRtklib)
            session.notifyFeed()
        }
        val status = mockGps?.status() ?: return
        if (alarmDestroyed || session !== mockSession || request != session?.accepted ||
            generation != session?.feed?.generation()
        ) return
        val scoped = ScopedMockGpsStatus(
            request = request ?: session?.initial,
            generation = generation,
            status = when {
                session == null -> status.takeIf { it.phase.isIdleMockStatus }
                request == null -> session.unavailableStatus()
                status.sessionId == request.sessionId && status.revision == request.revision -> status
                else -> null
            },
        )
        val previous = cachedMockStatus
        if (previous == scoped) return
        cachedMockStatus = scoped
        if (previous.status?.phase != scoped.status?.phase || previous.status?.issue != scoped.status?.issue) {
            scoped.status?.let {
                val issue = it.issue
                val failure = when (issue) {
                    MockGpsIssue.PERMISSION -> DiagnosticCode.MOCK_PERMISSION_REQUIRED to DiagnosticCause.PERMISSION
                    MockGpsIssue.ADD, MockGpsIssue.ENABLE -> DiagnosticCode.MOCK_PROVIDER_SETUP_FAILED to DiagnosticCause.FAILED
                    MockGpsIssue.PUBLISH -> DiagnosticCode.MOCK_PUBLISH_FAILED to DiagnosticCause.FAILED
                    MockGpsIssue.REMOVE, MockGpsIssue.MARKER -> DiagnosticCode.MOCK_PROVIDER_CLEANUP_FAILED to DiagnosticCause.FAILED
                    MockGpsIssue.OWNERSHIP_UNCERTAIN -> DiagnosticCode.MOCK_OWNERSHIP_UNCERTAIN to DiagnosticCause.UNAVAILABLE
                    MockGpsIssue.UNAVAILABLE, MockGpsIssue.ACTIVATION_REQUIRED ->
                        DiagnosticCode.MOCK_PROVIDER_UNAVAILABLE to DiagnosticCause.UNAVAILABLE
                    null -> null
                }
                if (failure != null) serviceDiagnostic(failure.first, DiagnosticSeverity.WARNING, failure.second,
                    DiagnosticLevel.VERBOSE)
                else recordRuntimeDiagnostic(DiagnosticCategory.MOCK_LOCATION, "DEBUG",
                    { "Mock GPS phase: ${it.phase.name}." })
            }
        }
        if (!alarmDestroyed && previous.transition() != scoped.transition()) publishDashboardSafely(state, epoch)
    }

    private fun authorizedNtripUpdateIntent(snapshot: RunningSetupSnapshot): Intent =
        Intent(this, RecordingForegroundService::class.java).apply {
            val source = snapshot.config.ntrip
            putExtra(EXTRA_NTRIP_ENABLED, source.enabled)
            putExtra(EXTRA_NTRIP_HOST, source.host)
            putExtra(EXTRA_NTRIP_PORT, source.port)
            putExtra(EXTRA_NTRIP_TRANSPORT_MODE, source.transportMode.name)
            putExtra(EXTRA_NTRIP_TLS_VERIFICATION, source.tlsVerification.storageValue)
            putExtra(EXTRA_NTRIP_UNSAFE_TLS_ACKNOWLEDGED, source.unsafeTlsAcknowledged)
            putExtra(EXTRA_NTRIP_MOUNTPOINT, source.mountpoint)
            putExtra(EXTRA_NTRIP_PROTOCOL_POLICY, source.protocolPolicy)
            putExtra(EXTRA_NTRIP_USERNAME, source.username)
            putExtra(EXTRA_NTRIP_PASSWORD, source.password.orEmpty())
            putExtra(EXTRA_NTRIP_SECRET_REF, source.secretRef)
            putExtra(EXTRA_NTRIP_GGA, "")
        }

    private fun rejectUnstagedSetupUpdate(message: String? = null) {
        state = state.copy(lastError = message ?: "Recording update requires a current validated request.",
            errorCategory = RecordingErrorCategory.SERVICE_LIFECYCLE,
            errorSeverity = RecordingErrorSeverity.DEGRADED)
        serviceDiagnostic(DiagnosticCode.LIVE_SETUP_REQUEST_REJECTED, DiagnosticSeverity.WARNING,
            DiagnosticCause.REJECTED, DiagnosticLevel.VERBOSE)
        broadcastState()
    }

    private fun sessionJsonWithSetupProvenance(metadata: SessionMetadata): String {
        val started = requireNotNull(startedSetupState) { "Recording setup provenance is unavailable." }
        val latest = requireNotNull(latestAcceptedSetupState) { "Recording setup provenance is unavailable." }
        return withRecordingSetupProvenance(exportSessionMetadata(metadata), started, latest)
    }

    private fun writePersistentReceiverConfig(intent: Intent) {
        fun reject(message: String, cause: DiagnosticCause) {
            state = state.copy(
                lastError = message,
                errorCategory = RecordingErrorCategory.RECEIVER_COMMAND,
                errorSeverity = RecordingErrorSeverity.DEGRADED,
            )
            serviceDiagnostic(DiagnosticCode.PERSISTENT_WRITE_REJECTED, DiagnosticSeverity.WARNING,
                cause, DiagnosticLevel.VERBOSE)
            broadcastState()
        }
        if (!running.get() || state.lifecycle != RecordingLifecycleState.RECORDING) {
            reject("Cannot write receiver configuration: recording service is not connected.", DiagnosticCause.UNAVAILABLE)
            return
        }
        val captureRuntime = runtime
        val usbTransport = transport
        if (captureRuntime == null || usbTransport == null) {
            reject("Cannot write receiver configuration: active receiver connection is unavailable.", DiagnosticCause.UNAVAILABLE)
            return
        }
        val commands = intent.getStringArrayListExtra(EXTRA_PERSISTENT_COMMANDS)
            .orEmpty()
            .map(String::trim)
            .filter(String::isNotBlank)
        if (commands.isEmpty()) {
            reject("Cannot write receiver configuration: no commands were provided.", DiagnosticCause.INVALID)
            return
        }
        val targetBaud = if (intent.hasExtra(EXTRA_PERSISTENT_TARGET_BAUD)) {
            try {
                validateBaud(intent.getIntExtra(EXTRA_PERSISTENT_TARGET_BAUD, activeSerialBaud), "persistent target baud")
            } catch (error: IllegalArgumentException) {
                reject("Cannot write receiver configuration: target baud must be between 9600 and 921600.",
                    DiagnosticCause.INVALID)
                return
            }
        } else {
            null
        }
        if (!persistentWriteInProgress.compareAndSet(false, true)) {
            reject("Persistent receiver configuration write is already in progress.", DiagnosticCause.REJECTED)
            return
        }
        val worker = Thread({
            try {
                writePersistentReceiverConfigAsync(captureRuntime, usbTransport, commands, targetBaud)
            } finally {
                persistentWriteInProgress.set(false)
                synchronized(persistentWriteThreadLock) {
                    if (persistentWriteThread === Thread.currentThread()) {
                        persistentWriteThread = null
                    }
                }
            }
        }, "rtkcollector-persistent-receiver-write")
        synchronized(persistentWriteThreadLock) {
            if (!running.get()) {
                persistentWriteInProgress.set(false)
                return
            }
            persistentWriteThread = worker
            worker.start()
        }
    }

    private fun writePersistentReceiverConfigAsync(
        captureRuntime: CaptureRuntime,
        usbTransport: AndroidUsbSerialTransport,
        commands: List<String>,
        targetBaud: Int?,
    ) {
        val diagnostics = sessionDiagnostics
        runCatching {
            diagnostics?.record("persistent-receiver-write-started", "Writing persistent receiver configuration.",
                fields = mapOf("commandCount" to commands.size))
            receiverTx.forConnection(captureRuntime).run({
                running.get() && !usbRecoveryNeeded.get() && runtime === captureRuntime && transport === usbTransport
            }) {
                if (targetBaud == null) {
                    sendPersistentCommandLines(captureRuntime, commands)
                } else {
                    val plan = Um980PersistentBaudPlan.build(currentHostBaud = activeSerialBaud, targetBaud = targetBaud)
                    executePersistentBaudPlan(plan, captureRuntime, usbTransport)
                    check(usbReadFence.publish(usbReadFence.beforeRead(), {
                        running.get() && runtime === captureRuntime && !usbRecoveryNeeded.get()
                    }) {
                        activeSerialBaud = targetBaud
                        activeTargetBaud = targetBaud
                        activeProfileBaud = targetBaud
                        activeBaudPlan = activeBaudPlan?.afterPersistentBaud(targetBaud)
                    }) { "Receiver operation canceled." }
                }
            }
            diagnostics?.record("persistent-receiver-write-succeeded", "Receiver configuration written.")
            if (running.get() && runtime === captureRuntime) {
                if (state.errorCategory == RecordingErrorCategory.RECEIVER_COMMAND &&
                    state.errorSeverity == RecordingErrorSeverity.DEGRADED) state = state.copy(
                        lastError = null, errorCategory = RecordingErrorCategory.NONE, errorSeverity = RecordingErrorSeverity.NONE)
                broadcastState()
            }
        }.onFailure { error ->
            if (stopForFatalRawStorageFailure(error)) return@onFailure
            if (!running.get()) return@onFailure
            val message = error.message ?: error.javaClass.simpleName
            diagnostics?.record("persistent-receiver-write-failed", "Receiver configuration write failed.", severity = "ERROR",
                fields = failureDiagnosticAttributes(error))
            state = state.copy(
                lastError = "Persistent receiver configuration failed: $message",
                errorCategory = RecordingErrorCategory.RECEIVER_COMMAND,
                errorSeverity = RecordingErrorSeverity.DEGRADED,
            )
            serviceDiagnostic(DiagnosticCode.PERSISTENT_WRITE_FAILED, DiagnosticSeverity.ERROR,
                operatorFailureCause(error))
            broadcastState()
        }
    }

    private fun executePersistentBaudPlan(
        plan: Um980PersistentBaudPlan,
        captureRuntime: CaptureRuntime,
        usbTransport: AndroidUsbSerialTransport,
    ) {
        plan.steps.forEach { step ->
            check(running.get() && runtime === captureRuntime && !usbRecoveryNeeded.get()) {
                "Recording stopped or receiver connection replaced."
            }
            when (step) {
                is Um980PersistentBaudStep.SendCommands -> sendPersistentCommandLines(captureRuntime, step.commands)
                Um980PersistentBaudStep.PauseAfterDeviceBaudCommands -> check(sessionCancellation.awaitDelay(500)) {
                    "Receiver operation canceled."
                }
                is Um980PersistentBaudStep.ReconfigureHostBaud -> {
                    usbTransport.reconfigureBaud(step.baud)
                    activeSerialBaud = step.baud
                }
                Um980PersistentBaudStep.VerifyReceiverAtTargetBaud -> verifyActiveReceiverConnection(captureRuntime)
                Um980PersistentBaudStep.ExpectSaveConfigOk -> Unit // Checked by the command's reply tap.
            }
        }
    }

    private fun sendPersistentCommandLines(captureRuntime: CaptureRuntime, commands: List<String>) {
        commands.forEach { command ->
            if (command.trim().equals("SAVECONFIG", ignoreCase = true)) {
                require(awaitActiveReply(captureRuntime, SAVE_CONFIG_OK_TIMEOUT_MILLIS,
                    ::isUm980SaveConfigOkResponse, framedOnly = true) { arm ->
                    sendCommandLines(captureRuntime, listOf(command), beforeWire = arm)
                }) { "SAVECONFIG was not acknowledged by receiver." }
            } else sendCommandLines(captureRuntime, listOf(command))
        }
    }

    private fun verifyActiveReceiverConnection(captureRuntime: CaptureRuntime) {
        val current = { running.get() && runtime === captureRuntime && !usbRecoveryNeeded.get() }
        require(awaitActiveReply(captureRuntime, 1_500, ::isPlausibleUm980MaintenanceResponse) { arm ->
            captureRuntime.sendToReceiver(um980VersionProbeBytes(), current, beforeWire = arm)
        }) {
            "Receiver did not respond after host baud reconfiguration."
        }
    }

    private fun awaitActiveReply(captureRuntime: CaptureRuntime, timeoutMillis: Long,
        matches: (ByteArray) -> Boolean, framedOnly: Boolean = false, transmit: (() -> Unit) -> Unit): Boolean {
        val read = checkNotNull(receiverRead) { "No active receiver for command reply." }
        val current = { running.get() && runtime === captureRuntime && receiverRead === read && !usbRecoveryNeeded.get() }
        val recorder = checkNotNull(activeRecorder)
        var tap: ReceiverReplyTap? = null
        return try {
            transmit {
                val armed = ReceiverReplyTap(read.physicalGeneration, recorder.admission.observedEnd(), framedOnly)
                check(current() && receiverReply.compareAndSet(null, armed)) { "Receiver command reply is no longer available." }
                tap = armed
            }
            val armed = checkNotNull(tap)
            awaitUm980Reply(timeoutMillis, read = {
                check(current()) { "Receiver operation canceled." }
                armed.read()
            }, matches = matches, waitForInput = { sessionCancellation.awaitDelay(50) },
                overlapBytes = if (framedOnly) 0 else 128)
        } finally {
            tap?.let { receiverReply.compareAndSet(it, null) }
        }
    }

    private fun stopRecording(sendShutdown: Boolean, reason: RecordingStopReason) {
        if (reason == RecordingStopReason.USER) {
            markRecovery(RecoveryStage.STOP_CONFIRMED)
            finishRecoveryPlayback(null, RecoveryStage.PLAYER_CANCELLED, SystemClock.elapsedRealtime())
        }
        retireMockSession()
        activeSetupSessionId?.let(RecordingStopConfirmation::retire)
        val canceledStartup = startupOwner.currentLease?.takeIf { !it.cancellation.isCancelled }
        startupOwner.cancel()
        sessionCancellation.cancel()
        receiverWatch?.cancel(false)
        receiverWatch = null
        var gracefulRuntime: CaptureRuntime? = null
        usbReadFence.detached {
            if (sendShutdown && receiverRead != null && !usbRecoveryNeeded.get()) gracefulRuntime = runtime
            retireProvisionalRead()
            invalidateReceiverRead()
            startupContinuation = null
            startupPublication = null
        }
        if (startupOwner.isBusy) canceledStartup?.let { startupStage(it, "canceled") }
        if (reason == RecordingStopReason.USER) {
            val generation = alarmGeneration
            alarmController?.userStop(generation)
            runCatching { alarmEffects?.cancelAudio(generation) }
            // Fence first. If the owner handed off before the fence, its latest
            // snapshot is already readable; a later handoff can use the fence.
            alarmPresentation.retire(generation)
            alarmController?.snapshot()?.takeIf { it.generation == generation }?.let {
                alarmPresentation.rememberStoppedRetirements(generation, it.transferIncidentsEndedByStop())
            }
            alarmLastDesired = alarmLastDesired.copy(revision = alarmLastDesired.revision + 1,
                visibleEpisodes = emptyList(), activeEpisodes = emptyList(), audio = null, terminalAlertPending = false,
                cues = emptyList())
            broadcastAlarmState()
        } else if (!alarmDestroyed && (running.get() || writers != null)) {
            alarmController?.post(AlarmCommand.TerminalStop(alarmGeneration,
                if (reason == RecordingStopReason.RAW_STORAGE_FAILURE) RecordingAlarmEvidence.STORAGE else RecordingAlarmEvidence.SERVICE,
                "Recording stopped unexpectedly: ${reason.name}", SystemClock.elapsedRealtime()))
        }
        if (running.get() || writers != null || stopping.get()) {
            val first = stopContext.request(reason)
            sessionDiagnostics?.record(if (first) "stop-requested" else "stop-contributing-cause",
                reason.name, correlationId = stopContext.correlationId, critical = true,
                fields = mapOf("stopReason" to reason.name))
            if (first) {
                reportReceiverHealth(DiagnosticCode.RECORDING_STOP_REQUESTED, DiagnosticSeverity.INFO, DiagnosticCause.UNKNOWN, 0)
                recordRuntimeDiagnostic(DiagnosticCategory.SERVICE, "NOTICE", { "Recording stop requested: ${reason.name}" })
            }
        }
        if (!stopping.compareAndSet(false, true)) {
            runCatching { broadcastState() }
            return
        }
        val wasRunning = synchronized(correctionCommitLock) { running.getAndSet(false) }
        synchronized(coordinateAveragingController) {
            coordinateAveragingController.endSession()
            updateCoordinateAverageState(null)
        }
        usbIdentity.stop()
        usbConsent.stop()
        usbRecoveryNeeded.set(false)
        alarmMain.post { usbPermissionIntent?.cancel(); usbPermissionIntent = null }
        activeSetupSessionId?.let { sessionId ->
            RecordingSetupBridge.current()?.takeIf { it.sessionId == sessionId }?.let { latestAcceptedSetupState = it }
            RecordingSetupBridge.stop(sessionId)
        }
        activeSetupSessionId = null
        lastSetupReceipt = null
        if (
            !wasRunning &&
            runtime == null &&
            writers == null &&
            transport == null &&
            reconnectTransport == null &&
            usbReconnectThread == null &&
            !usbReinitialization.isBusy &&
            captureThread == null &&
            persistentWriteThread == null &&
            ntripReconnectThread == null &&
            ntripController == null &&
            casterUploadController == null &&
            rtklibWorker == null &&
            advisoryFanout == null &&
            !startupOwner.isBusy
        ) {
            releaseReceiverConnectionLease()
            stopping.set(false)
            return
        }
        routineStateBroadcastRateLimiter.reset()
        state = state.copy(lifecycle = RecordingLifecycleState.STOPPING, running = false)
        stopDispatcher.request(fence = {}, cleanup = { finishRecordingStop(gracefulRuntime) }, failed = { error ->
            stopping.set(true)
            val cleanupState = if (stopDispatcher.isBusy) "cleanup failed and will retry" else
                "cleanup worker could not start; restart the app after preserving existing files"
            state = if (state.errorSeverity == RecordingErrorSeverity.FATAL) state.copy(lifecycle = RecordingLifecycleState.STOPPING,
                running = false) else state.copy(lifecycle = RecordingLifecycleState.STOPPING, running = false,
                lastError = "Stopping: $cleanupState. Existing files remain protected. ${error.message ?: error.javaClass.simpleName}",
                errorCategory = RecordingErrorCategory.SERVICE_LIFECYCLE, errorSeverity = RecordingErrorSeverity.DEGRADED)
            recordRuntimeDiagnostic(DiagnosticCategory.SERVICE, "ERROR", { "Recording $cleanupState; resources remain owned." })
            runCatching { broadcastState() }
        })
    }

    private fun finishRecordingStop(gracefulRuntime: CaptureRuntime?) {
        recordSessionEvent("shutdown-started", "Stopping recording producers.")
        runCatching { broadcastState() }
        var shutdownTx: ShutdownCommandProducer? = null
        var shutdownStopped = true
        if (gracefulRuntime != null && shutdownCommands.isNotEmpty() && shutdownSent.compareAndSet(false, true)) {
            runCatching {
                gracefulRuntime.let { captureRuntime ->
                    val producer = ShutdownCommandProducer { allowed ->
                        check(receiverTx.forConnection(captureRuntime).tryShutdown(100) {
                            sendCommandLines(captureRuntime, shutdownCommands, CompilePhase.STOP) {
                                allowed() && runtime === captureRuntime
                            }
                        }) { "Receiver TX is blocked; shutdown commands skipped before cancellation-close." }
                    }
                    shutdownTx = producer
                    shutdownStopped = producer.await(shutdownWaitMillis)
                    check(shutdownStopped) { "Receiver shutdown TX timed out. Waiting for the active write to return." }
                    producer.failure?.let { throw it }
                }
            }.onFailure { error ->
                stopContext.request(RecordingStopReason.SHUTDOWN_COMMAND_FAILURE)
                serviceDiagnostic(DiagnosticCode.STOP_SHUTDOWN_COMMAND_FAILED, DiagnosticSeverity.WARNING,
                    if (shutdownStopped) operatorFailureCause(error) else DiagnosticCause.TIMEOUT)
                sessionDiagnostics?.record("shutdown-command-failed", "Receiver shutdown command failed.",
                    "ERROR", stopContext.correlationId, critical = true)
                state = state.copy(
                    lastError = error.message,
                    errorCategory = RecordingErrorCategory.RECEIVER_COMMAND,
                    errorSeverity = RecordingErrorSeverity.DEGRADED,
                ).preservingFatalError(state)
                runCatching { broadcastState() }
            }
        }
        if (shutdownStopped) recordSessionEvent("shutdown-commands-finished", "Receiver shutdown command phase finished.")
        if (startupOwner.isBusy) {
            // Cancel USB only after the qualified handle had its shutdown
            // opportunity. Provisional handles never enter the shutdown writer.
            runCatching { transport?.close() }
            runCatching { reconnectTransport?.close() }
            var rawRetired = !rawReaderOwnsStorage.get() || tryStopCapture(CAPTURE_SHUTDOWN_WAIT_MILLIS)
            var reportedDelay = false
            while (!startupOwner.awaitStopped(1_000)) {
                if (!reportedDelay) {
                    reportedDelay = true
                    serviceDiagnostic(DiagnosticCode.STOP_FINALIZATION_DEFERRED, DiagnosticSeverity.WARNING,
                        DiagnosticCause.TIMEOUT)
                }
                if (!rawRetired) rawRetired = tryStopCapture(CAPTURE_SHUTDOWN_RETRY_MILLIS)
                startupOwner.currentLease?.let { lease -> startupOwner.retainForCleanup(lease) {
                    state = if (state.errorSeverity == RecordingErrorSeverity.FATAL)
                        state.copy(lifecycle = RecordingLifecycleState.STOPPING, running = false)
                    else state.copy(lifecycle = RecordingLifecycleState.STOPPING, running = false,
                        lastError = "Stopping: waiting for receiver initialization to release session writers.",
                        errorCategory = RecordingErrorCategory.SERVICE_LIFECYCLE,
                        errorSeverity = RecordingErrorSeverity.DEGRADED)
                } }
                runCatching { broadcastState() }
            }
        }
        val captureStopped = tryStopCapture(CAPTURE_SHUTDOWN_WAIT_MILLIS)
        val usbReconnectStopped = tryStopUsbReconnect(CAPTURE_SHUTDOWN_WAIT_MILLIS)
        // Drain pre-Stop NTRIP admission only after giving the primary RX stream its own close barrier.
        synchronized(ntripReconnectThreadLock) { synchronized(ntripOperationLock) { Unit } }
        val ntripReconnectStopped = tryStopNtripReconnect(NTRIP_RECONNECT_SHUTDOWN_WAIT_MILLIS)
        val activeNtripController = ntripController
        val ntripStopped = activeNtripController == null ||
            tryStopNtrip(activeNtripController, NTRIP_SHUTDOWN_WAIT_MILLIS)
        val persistentWriteStopped = tryStopPersistentWrite(PERSISTENT_WRITE_SHUTDOWN_WAIT_MILLIS)
        val activeRtklibWorker = rtklibWorker
        val rtklibStopped = activeRtklibWorker == null ||
            tryStopRtklib(activeRtklibWorker, RTKLIB_SHUTDOWN_WAIT_MILLIS)
        val activeCasterUpload = casterUploadController
        val casterUploadStopped = activeCasterUpload == null ||
            tryStopCasterUpload(activeCasterUpload, CASTER_UPLOAD_SHUTDOWN_WAIT_MILLIS)
        val activeAdvisoryFanout = advisoryFanout
        val advisoryStopped = activeAdvisoryFanout == null ||
            tryShutdownAdvisory(activeAdvisoryFanout, ADVISORY_SHUTDOWN_WAIT_MILLIS)
        if (
            !shutdownStopped ||
            !ntripReconnectStopped ||
            !ntripStopped ||
            !captureStopped ||
            !usbReconnectStopped ||
            !persistentWriteStopped ||
            !rtklibStopped ||
            !casterUploadStopped ||
            !advisoryStopped
        ) {
            val pendingComponents = buildList {
                if (!shutdownStopped) add("receiver shutdown TX")
                if (!ntripReconnectStopped) add("NTRIP reconnect coordinator")
                if (!ntripStopped) add("NTRIP correction intake")
                if (!captureStopped) add("USB capture")
                if (!usbReconnectStopped) add("USB reinitialization")
                if (!persistentWriteStopped) add("persistent receiver configuration")
                if (!rtklibStopped) add("RTKLIB processing")
                if (!casterUploadStopped) add("caster upload")
                if (!advisoryStopped) add("advisory processing")
            }.joinToString(" and ")
            val errorBeforeDeferredFinalization = state.recordingErrorSnapshot()
            state = if (state.errorSeverity == RecordingErrorSeverity.FATAL) {
                state.copy(lifecycle = RecordingLifecycleState.STOPPING)
            } else {
                state.copy(
                    lifecycle = RecordingLifecycleState.STOPPING,
                    lastError = "Stopping: waiting for $pendingComponents to release session writers.",
                    errorCategory = RecordingErrorCategory.SERVICE_LIFECYCLE,
                    errorSeverity = RecordingErrorSeverity.DEGRADED,
                )
            }
            serviceDiagnostic(DiagnosticCode.STOP_FINALIZATION_DEFERRED, DiagnosticSeverity.WARNING,
                DiagnosticCause.TIMEOUT)
            runCatching { broadcastState() }
            Thread(
                {
                    var reconnectCoordinatorStopped = ntripReconnectStopped
                    var correctionIntakeStopped = ntripStopped
                    var captureWorkerStopped = captureStopped
                    var usbRecoveryWorkerStopped = usbReconnectStopped
                    var persistentStopped = persistentWriteStopped
                    var rtklibWorkerStopped = rtklibStopped
                    var casterStopped = casterUploadStopped
                    var fanoutStopped = advisoryStopped
                    while (
                        !shutdownStopped ||
                        !reconnectCoordinatorStopped ||
                        !correctionIntakeStopped ||
                        !captureWorkerStopped ||
                        !usbRecoveryWorkerStopped ||
                        !persistentStopped ||
                        !rtklibWorkerStopped ||
                        !casterStopped ||
                        !fanoutStopped
                    ) {
                        if (!shutdownStopped) {
                            shutdownStopped = shutdownTx?.await(CAPTURE_SHUTDOWN_RETRY_MILLIS) != false
                            if (shutdownStopped) recordSessionEvent("shutdown-commands-finished", "Receiver shutdown TX returned.")
                        }
                        if (!captureWorkerStopped) {
                            captureWorkerStopped = tryStopCapture(CAPTURE_SHUTDOWN_RETRY_MILLIS)
                        }
                        if (!usbRecoveryWorkerStopped) {
                            usbRecoveryWorkerStopped = tryStopUsbReconnect(CAPTURE_SHUTDOWN_RETRY_MILLIS)
                        }
                        if (!reconnectCoordinatorStopped) {
                            reconnectCoordinatorStopped = tryStopNtripReconnect(
                                NTRIP_RECONNECT_SHUTDOWN_RETRY_MILLIS,
                            )
                        }
                        if (!correctionIntakeStopped && activeNtripController != null) {
                            correctionIntakeStopped = tryStopNtrip(
                                activeNtripController,
                                NTRIP_SHUTDOWN_RETRY_MILLIS,
                            )
                        }
                        if (!persistentStopped) {
                            persistentStopped = tryStopPersistentWrite(
                                PERSISTENT_WRITE_SHUTDOWN_RETRY_MILLIS,
                            )
                        }
                        if (!rtklibWorkerStopped && activeRtklibWorker != null) {
                            rtklibWorkerStopped = tryStopRtklib(
                                activeRtklibWorker,
                                RTKLIB_SHUTDOWN_RETRY_MILLIS,
                            )
                        }
                        if (!casterStopped && activeCasterUpload != null) {
                            casterStopped = tryStopCasterUpload(
                                activeCasterUpload,
                                CASTER_UPLOAD_SHUTDOWN_RETRY_MILLIS,
                            )
                        }
                        if (!fanoutStopped && activeAdvisoryFanout != null) {
                            fanoutStopped = tryShutdownAdvisory(
                                activeAdvisoryFanout,
                                ADVISORY_SHUTDOWN_RETRY_MILLIS,
                            )
                        }
                    }
                    completeRecordingStop(
                        casterUploadSnapshot = activeCasterUpload?.snapshot(),
                        errorBeforeDeferredFinalization = errorBeforeDeferredFinalization,
                    )
                },
                "rtkcollector-stop-finalizer",
            ).apply {
                isDaemon = true
                start()
            }
            return
        }
        completeRecordingStop(activeCasterUpload?.snapshot())
    }

    private fun tryStopCapture(timeoutMillis: Long): Boolean = retireAfterCaptureBarrier(
        retire = { retireUsbConnectionsForStop(timeoutMillis) },
        awaitProducer = await@{
            val thread = synchronized(captureThreadLock) { captureThread }
            if (thread != null) {
                if (thread === Thread.currentThread()) return@await false
                try { thread.join(timeoutMillis) } catch (_: InterruptedException) {
                    Thread.interrupted(); return@await false
                }
                if (thread.isAlive) return@await false
                synchronized(captureThreadLock) { if (captureThread === thread) captureThread = null }
            }
            val rawClose = writers?.closeRaw()
            if (rawClose?.hasFatalIssue == true && earlyRawCloseFailure.compareAndSet(false, true)) {
                stopContext.request(RecordingStopReason.WRITER_CLOSE_FAILURE)
                state = state.copy(lastError = rawClose.userMessage ?: "Unable to finalize receiver-rx.raw.",
                    errorCategory = RecordingErrorCategory.STORAGE, errorSeverity = RecordingErrorSeverity.FATAL,
                    rawRecordingActive = false)
                runCatching { broadcastState() }
            }
            true
        },
    )

    private fun retireUsbConnectionsForStop(timeoutMillis: Long): Boolean {
        // Either transport may currently own the USB connection during a reconnect transition.
        val closeResults = listOf(runCatching { transport?.close() }, runCatching { reconnectTransport?.close() })
        val retired = closeResults.all { it.isSuccess }
        closeResults.mapNotNull { it.exceptionOrNull() }.forEach { failure ->
            recordRuntimeDiagnostic(DiagnosticCategory.USB, "ERROR", { "USB handle close failed; cleanup will retry." },
                { failureDiagnosticAttributes(failure, artifact = "usb-connection", operation = "close") +
                    ProcessDiagnosticIdentity.attributes(android.os.Process.myPid()) },
                code = DiagnosticCode.STOP_USB_CLOSE_FAILED)
        }
        if (!retired && timeoutMillis > 0) {
            try { Thread.sleep(timeoutMillis.coerceAtMost(1_000)) }
            catch (_: InterruptedException) { Thread.interrupted() }
        }
        return retired
    }

    private fun tryStopUsbReconnect(timeoutMillis: Long): Boolean = retireAfterCaptureBarrier(
        retire = { retireUsbConnectionsForStop(timeoutMillis) },
        awaitProducer = await@{
            val thread = synchronized(usbReconnectLock) { usbReconnectThread }
            if (thread != null) {
                if (thread === Thread.currentThread()) return@await false
                try { thread.join(timeoutMillis) } catch (_: InterruptedException) {
                    Thread.interrupted(); return@await false
                }
                if (thread.isAlive) return@await false
            }
            usbReinitialization.awaitStopped(timeoutMillis)
        },
    )

    private fun tryStopNtripReconnect(timeoutMillis: Long): Boolean {
        val thread = synchronized(ntripReconnectThreadLock) { ntripReconnectThread } ?: return true
        thread.interrupt()
        if (thread === Thread.currentThread()) return false
        try {
            thread.join(timeoutMillis)
        } catch (_: InterruptedException) {
            Thread.interrupted()
            return false
        }
        if (thread.isAlive) return false
        synchronized(ntripReconnectThreadLock) {
            if (ntripReconnectThread === thread) {
                ntripReconnectThread = null
            }
        }
        return true
    }

    private fun tryStopPersistentWrite(timeoutMillis: Long): Boolean {
        val thread = synchronized(persistentWriteThreadLock) { persistentWriteThread } ?: return true
        if (thread !== Thread.currentThread()) {
            try {
                thread.join(timeoutMillis)
            } catch (_: InterruptedException) {
                Thread.interrupted()
                return false
            }
        }
        return thread !== Thread.currentThread() && !thread.isAlive
    }

    private fun tryShutdownAdvisory(fanout: AsyncAdvisoryFanout, timeoutMillis: Long): Boolean =
        try {
            fanout.shutdown(timeoutMillis)
        } catch (_: InterruptedException) {
            Thread.interrupted()
            false
        }

    private fun tryStopNtrip(
        controller: NtripRuntimeController,
        timeoutMillis: Long,
    ): Boolean =
        try {
            synchronized(ntripOperationLock) {
                controller.stop(timeoutMillis)
            }
        } catch (_: InterruptedException) {
            Thread.interrupted()
            false
        } catch (_: Throwable) {
            false
        }

    private fun tryStopCasterUpload(
        controller: NtripCasterUploadController,
        timeoutMillis: Long,
    ): Boolean =
        try {
            controller.stop(timeoutMillis)
        } catch (_: InterruptedException) {
            Thread.interrupted()
            false
        } catch (_: Throwable) {
            false
        }

    private fun tryStopRtklib(worker: RtklibWorker, timeoutMillis: Long): Boolean =
        try {
            worker.shutdown(timeoutMillis)
        } catch (_: InterruptedException) {
            Thread.interrupted()
            false
        } catch (_: Throwable) {
            false
        }

    private fun completeRecordingStop(
        casterUploadSnapshot: NtripCasterUploadSnapshot?,
        errorBeforeDeferredFinalization: RecordingErrorSnapshot? = null,
    ) {
        val essential = sessionDiagnostics
        essential?.record("shutdown-producers-stopped", "All recording producers have released session writers.",
            correlationId = stopContext.correlationId, critical = true)
        if (essential != null) {
            if (essentialStopSealed.compareAndSet(false, true)) {
                casterUploadSnapshot?.let { snapshot ->
                    essential.record("base-caster-upload-final", "Caster upload stopped.",
                        correlationId = stopContext.correlationId, critical = true,
                        fields = mapOf("state" to snapshot.state, "uploadedBytes" to snapshot.bytesUploaded,
                            "droppedBytes" to snapshot.bytesDropped, "bitrateKbps" to snapshot.bitrateKbps,
                            "rtcmHz" to snapshot.totalRtcmHz, "stopReason" to snapshot.stopReason))
                }
                essential.record("stop-finalized", "Producers stopped; finalizing session.",
                    correlationId = stopContext.correlationId, critical = true)
                essential.seal()
            }
        }
        val producerFailed = rtklibWorker?.snapshot()?.state == RtklibEngineState.FAILED
        solutionRecordingHealth?.observe(solutionPaths(liveSolutionWriters?.health().orEmpty(), !producerFailed))
        val savingFailed = solutionRecordingHealth?.hasFailed() == true
        val closed = closeRecordingSessionWriters(writers, essential, solutions = liveSolutionWriters)
        val indexRequired = activeSessionMetadata?.correctionIndexVersion != null
        val correctionIntegrity = if (indexRequired && closed.outcome == "FINALIZED") {
            runCatching { activeRecorder?.finishCorrectionIntegrity() }.getOrNull()
        } else null
        var storage = ExportStorage.FULL
        val finalization = if (retainedStorageFailureReport.issues.isEmpty()) closed else closed.copy(
            outcome = "CLOSE_FAILED", closeReport = SessionWriterCloseReport(closed.closeReport.issues + retainedStorageFailureReport.issues))
        synchronized(runtimeLock) {
            val closeReport = finalization.closeReport
            if (closeReport.issues.isNotEmpty()) {
                closeReport.issues.forEach { issue ->
                    recordRuntimeDiagnostic(DiagnosticCategory.STORAGE, issue.severity.name,
                        { "Session artifact close failed." }, { writerIssueDiagnosticAttributes(issue) +
                            ProcessDiagnosticIdentity.attributes(android.os.Process.myPid()) },
                        code = DiagnosticCode.SESSION_ARTIFACT_FAILED)
                }
                stopContext.request(RecordingStopReason.WRITER_CLOSE_FAILURE)
                if (!alarmDestroyed && stopContext.initiator != RecordingStopReason.USER) alarmController?.post(AlarmCommand.TerminalStop(
                    alarmGeneration, RecordingAlarmEvidence.STORAGE, "Additional recording close failure.", SystemClock.elapsedRealtime()))
                state = state.copy(
                    lastError = closeReport.userMessage,
                    errorCategory = RecordingErrorCategory.STORAGE,
                    errorSeverity = if (closeReport.hasFatalIssue) {
                        RecordingErrorSeverity.FATAL
                    } else {
                        RecordingErrorSeverity.DEGRADED
                    },
                    rawRecordingActive = false,
                ).preservingFatalError(state)
                recordRuntimeDiagnostic(
                    category = DiagnosticCategory.STORAGE,
                    severity = state.errorSeverity.name,
                    message = { "Session writer close failed." },
                    code = DiagnosticCode.STOP_FINALIZATION_FAILED,
                )
            }
            val outcome = if (finalization.outcome == "FINALIZED" &&
                (savingFailed || (indexRequired && correctionIntegrity == null)))
                "EVIDENCE_INCOMPLETE" else finalization.outcome
            if (outcome == "EVIDENCE_INCOMPLETE") {
                recordRuntimeDiagnostic(DiagnosticCategory.SERVICE, "DEGRADED", {
                    when {
                        finalization.pendingSolutions.isNotEmpty() -> "Healthy streams closed; still finalizing " +
                            finalization.pendingSolutions.joinToString { it.fileName } + "."
                        savingFailed -> NO_POSITIONS_SAVING_MESSAGE
                        else -> "Essential evidence is incomplete; recording streams finalized independently."
                    }
                })
            }
            runCatching {
                activeSessionMetadata?.copy(stoppedAt = Instant.now().toString(),
                    stopReason = stopContext.initiator?.name, stopOutcome = outcome,
                    stopCorrelationId = stopContext.correlationId,
                    stopContributingReasons = stopContext.contributors.joinToString(",") { it.name },
                    diagnosticDroppedRecords = essential?.droppedRecords,
                    diagnosticWriteFailures = essential?.writeFailures,
                    receiverBytesReceived = activeRecorder?.admission?.observedEnd(),
                    receiverBytesSaved = activeRecorder?.receiverRxBytes,
                    correctionBytesReceived = activeRecorder?.correctionBytesReceived,
                    correctionBytesSaved = activeRecorder?.correctionInputBytes,
                    correctionIntegrity = correctionIntegrity,
                    baseCasterUploadFinalStatus = casterUploadSnapshot?.state)?.let { metadata ->
                    writers?.writeSessionJson(sessionJsonWithSetupProvenance(metadata))
                    activeSessionMetadata = metadata
                    if (writers is PathRecordingSessionWriters && outcome == "FINALIZED" &&
                        stopContext.initiator == RecordingStopReason.USER &&
                        CompactSessionExports.isUm980(metadata.receiverDriverId)
                    ) {
                        storage = ExportStorage.entries.firstOrNull { it.name == metadata.exportStorage } ?: ExportStorage.FULL
                    }
                }
            }.onFailure { failure ->
                stopContext.request(RecordingStopReason.WRITER_CLOSE_FAILURE)
                state = state.copy(
                    lastError = "Recording stopped, but session metadata could not be finalized. Recorded files were kept.",
                    errorCategory = RecordingErrorCategory.STORAGE,
                    errorSeverity = RecordingErrorSeverity.DEGRADED,
                    errorTransferDirection = null,
                    errorTransferIncident = null,
                    correctionStallError = false,
                ).preservingFatalError(state)
                recordRuntimeDiagnostic(DiagnosticCategory.STORAGE, "ERROR", { "Session stop metadata could not be persisted." },
                    { failureDiagnosticAttributes(failure, artifact = "session.json", operation = "write") +
                        ProcessDiagnosticIdentity.attributes(android.os.Process.myPid()) +
                        mapOf("sessionId" to (activeSessionMetadata?.sessionUuid ?: "unknown")) },
                    code = DiagnosticCode.STOP_FINALIZATION_FAILED)
            }
        }
        writerLease?.close()
        writerLease = null
        liveSolutionWriters = null
        solutionRecordingHealth = null
        receiverSolutionFramingUnavailable = false
        activeSessionLocation?.let { location ->
            ActiveRecordingSessionRegistry.deactivate(location)
            if (storage != ExportStorage.FULL) CompactSessionExports.schedule(location, storage)
        }
        activeSessionLocation = null
        runtime = null
        receiverRead = null
        ubloxFrequencyDisplay = null
        transport = null
        reconnectTransport = null
        provisionalUsbRx = null
        startupReceiverAdmitted = false
        startupPublication = null
        activeStreamPolicy = null
        writers = null
        advisoryFanout = null
        checkedReceiverSink = null
        activeSessionMetadata = null
        startedSetupState = null
        latestAcceptedSetupState = null
        val finalRtcmFrames = rtcmFrameCount()
        activeRecorder = null
        ntripHandover.set(CorrectionHandoverPresentation())
        activeEventSink = null
        sessionDiagnostics = null
        activeBaudPlan = null
        activeUsbVid = null
        initialUsbSiblings = emptySet()
        activeUsbSerial = null
        activeUsbPid = null
        activeUsbOpenPolicy = null
        activeSerialBaud = 230400
        activeTargetBaud = 230400
        ntripController = null
        activeNtripRuntimeConfig = null
        activeCasterUploadSecurityPolicy = null
        ntripReconnectRequested.set(false)
        casterUploadController = null
        startupUploadAdmitted = false
        boundUploadAlarm = null
        rtklibWorker = null
        standaloneSolverObserver = null
        correctionSolver = null
        correctionSolverStart = null
        activeWorkflowUsesNtrip = false
        activeSatelliteTelemetry = SatelliteTelemetryCapability.NONE
        activeSatelliteTelemetryObserved = false
        satelliteMonitorController.clear()
        shutdownCommands = emptyList()
        solutionCandidates.clear()
        receiverSolutionReceipts.clear()
        lastUbloxNavSat = null
        releaseWakeLock()
        if (errorBeforeDeferredFinalization != null) {
            state = state.restoreErrorAfterCompletedFinalization(errorBeforeDeferredFinalization)
        }
        state = state.copy(
            running = false,
            lifecycle = if (state.errorSeverity == RecordingErrorSeverity.FATAL) {
                RecordingLifecycleState.FAILED
            } else {
                RecordingLifecycleState.STOPPED
            },
            rawRecordingActive = false,
            correctionsActive = false,
            rtcmFrames = finalRtcmFrames,
            baseCasterUploadState = "Disabled",
            baseCasterUploadUrl = "n/a",
            baseCasterUploadBytes = 0,
            baseCasterUploadDroppedBytes = 0,
            baseCasterUploadLastError = null,
            baseCasterUploadBitrateKbps = 0.0,
            baseCasterUploadRtcmHz = 0.0,
            baseCasterUploadMessageRates = "",
            baseCasterUploadRetryMode = "",
            baseCasterUploadRetryDelaySeconds = 0,
            baseCasterUploadConsecutiveFailures = 0,
            baseCasterUploadSafetyEnabled = false,
            baseCasterUploadSafetyForced = false,
            baseCasterUploadSafetyMaxBitrateKbps = 35,
            baseCasterUploadSafetyBitrateWindowSeconds = 60,
            baseCasterUploadSafetyMaxSessionUploadMb = 500,
            baseCasterUploadNoDataTimeoutSeconds = 12,
            baseCasterUploadStopAfterConsecutiveFailures = 5,
            baseCasterUploadStopReason = null,
            rtklibState = "Disabled",
            rtklibRoutePlan = "n/a",
            rtklibSnapshotId = "n/a",
            rtklibLastError = null,
            rtklibFixClass = "n/a",
            rtklibSolutionAgeMs = null,
            rtklibLatLon = "n/a",
            rtklibEllipsoidalHeight = "n/a",
            rtklibAccuracyHv = "n/a",
            rtklibRoverQueueBytes = 0,
            rtklibCorrectionQueueBytes = 0,
            rtklibDroppedRoverBytes = 0,
            rtklibDroppedCorrectionBytes = 0,
            rtklibDecodedRoverEpochs = 0,
            rtklibDecodedCorrectionMessages = 0,
            rtklibOutputNmeaLines = 0,
            rtklibOutputPosLines = 0,
            solutionSavingFailed = false,
            failedSolutionFiles = emptyList(),
            ubloxFrequency = "Frequency RAWX/SFRBX/TM2/NAV-PVT/NAV-SAT/NAV-DOP/GGA -/-/-/-/-/-/- Hz",
        ).clearBestSolutionFields(
            ubloxFrequency = "Frequency RAWX/SFRBX/TM2/NAV-PVT/NAV-SAT/NAV-DOP/GGA -/-/-/-/-/-/- Hz",
        )
        releaseReceiverConnectionLease()
        if (stopContext.initiator != null) {
            reportReceiverHealth(DiagnosticCode.RECORDING_STOPPED, DiagnosticSeverity.INFO, DiagnosticCause.UNKNOWN, 0)
        }
        stopping.set(false)
        runCatching { broadcastState() }
        alarmMain.post {
            val desired = alarmController?.snapshot() ?: AlarmDesiredState.EMPTY
            handleAlarmDesired(desired)
            requestAlarmReconcile(desired)
            if (!alarmOwnsRecording() && !alarmKeepsAlive()) requestAlarmExit()
        }
    }

    private fun sendCommandLines(
        captureRuntime: CaptureRuntime,
        commands: List<String>,
        phase: CompilePhase = CompilePhase.START,
        beforeWire: (() -> Unit)? = null,
        current: () -> Boolean = {
            (phase == CompilePhase.STOP || running.get() && !usbRecoveryNeeded.get()) && runtime === captureRuntime
        },
    ) {
        if (commands.isEmpty()) return
        val script = commands.joinToString("\n")
        val compiled = compileReceiverCommands(phase, activeReceiverFamily, script)
        val budget = if (phase == CompilePhase.STOP) ShutdownCommandBudget(SystemClock.elapsedRealtime()) else null
        compiled.forEach { command ->
            receiverTx.forConnection(captureRuntime).run(current) {
                budget?.requireTime(SystemClock.elapsedRealtime())
                captureRuntime.sendToReceiver(command.payload, current, beforeWire)
                if (phase == CompilePhase.STOP) Thread.sleep(100)
                else if (!sessionCancellation.awaitDelay(100) || !current()) throw ReceiverOperationCancelledException()
            }
        }
    }

    private fun configureProvisional(
        plan: Um980BaudTransitionPlan,
        captureRuntime: CaptureRuntime,
        usbTransport: AndroidUsbSerialTransport,
        proof: ProvisionalReceiverProof,
        current: () -> Boolean,
        onStage: (String) -> Unit,
    ): Boolean = receiverTx.forConnection(captureRuntime).run(current) {
        fun send(stage: String, commands: List<String>) {
            onStage(stage)
            sendCommandLines(captureRuntime, commands, current = current)
        }
        if (plan.steps.none { it is Um980BaudStep.ReconfigureHostBaud }) {
            plan.steps.filterIsInstance<Um980BaudStep.SendCommands>().forEach { send(it.startupStage, it.commands) }
            return@run current()
        }
        check(activeReceiverFamily == "um980") { "Only a validated UM980 profile may change receiver baud." }
        val protocol = checkNotNull(org.rtkcollector.app.receiver.FirmwareProtocol.forFamily(activeReceiverFamily))
        val passive = streamPolicy(activeReceiverFamily, emptyList(), activeSessionMetadata?.mode ?: SessionMode.ROVER)
        var hostBaud = (plan.steps.first() as Um980BaudStep.OpenHostAtProfileBaud).baud
        val port = object : LinkPort {
            override fun checkRate(baud: Int, timeoutMs: Long): RateProof {
                if (hostBaud != baud) {
                    switchHost(baud)
                    drain()
                }
                if (!current()) return RateProof.INCONCLUSIVE
                onStage("rate-attempt")
                val passiveBudget = minOf(200L, timeoutMs)
                val passiveResult = proof.await(proof.arm(passive), passiveBudget, current)
                if (passiveResult == RateProof.VERIFIED || !current()) {
                    if (passiveResult == RateProof.VERIFIED) onStage("rate-verified")
                    return passiveResult
                }
                var probe = 0L
                var replyDeadline = 0L
                captureRuntime.sendToReceiver(protocol.request, current, beforeWire = {
                    // Finish any pre-query read before arming, but never hold
                    // runtimeLock during the write or reply wait.
                    synchronized(runtimeLock) {
                        if (!current()) throw ReceiverOperationCancelledException()
                        probe = proof.arm()
                        replyDeadline = SystemClock.elapsedRealtime() + timeoutMs
                    }
                })
                return proof.awaitProbe(probe, replyDeadline, current).also {
                    if (it == RateProof.VERIFIED) onStage("rate-verified")
                    else if (current()) onStage("rate-inconclusive")
                }
            }

            override fun send(stage: String, commands: List<String>) {
                onStage(stage)
                sendCommandLines(captureRuntime, commands, current = current)
            }
            override fun awaitSettle(delayMs: Long): Boolean = sessionCancellation.awaitDelay(delayMs) && current()
            override fun switchHost(baud: Int) {
                if (!current()) throw ReceiverOperationCancelledException()
                onStage("host-baud")
                usbTransport.reconfigureBaud(baud)
                hostBaud = baud
            }
            override fun drain() {
                onStage("rx-drain")
                awaitCaptureDrain(current)
            }
        }
        Um980LinkNegotiator.runAttempt(plan, port, current) == LinkResult.CONFIGURED
    }

    private fun List<String>.validatedCommands(): List<String> {
        val isUblox = activeReceiverFamily.startsWith("ublox", ignoreCase = true)
        return asSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .onEach { command ->
                if (!isUblox) {
                    Um980RuntimeCommandValidator.validateRuntimeCommand(command)
                }
            }
            .toList()
    }

    private fun validateBaud(value: Int, label: String): Int {
        require(value in 9600..921600) { "$label must be between 9600 and 921600." }
        return value
    }

    private fun validatePort(value: Int): Int {
        require(value in 1..65535) { "NTRIP port must be between 1 and 65535." }
        return value
    }

    private fun ntripDisplayUrl(intent: Intent): String {
        val host = intent.getStringExtra(EXTRA_NTRIP_HOST).orEmpty()
        val mountpoint = intent.getStringExtra(EXTRA_NTRIP_MOUNTPOINT).orEmpty()
        if (host.isBlank() || mountpoint.isBlank()) return "n/a"
        val port = intent.getIntExtra(EXTRA_NTRIP_PORT, 2101)
        return "$host:$port/$mountpoint"
    }

    private fun ntripDisplayUrl(config: NtripRuntimeConfig): String =
        "${config.request.host}:${config.request.port}/${config.request.mountpoint}"

    private fun latLonDisplay(latDeg: Double?, lonDeg: Double?): String =
        if (latDeg == null || lonDeg == null) "n/a" else "%.9f, %.9f".format(java.util.Locale.US, latDeg, lonDeg)

    private fun metersDisplay(value: Double?): String =
        if (value == null) "n/a" else "%.3f m".format(java.util.Locale.US, value)

    private fun accuracyMetersDisplay(value: Double?): String =
        when {
            value == null -> "n/a"
            kotlin.math.abs(value) < 0.01 -> "%.1f mm".format(java.util.Locale.US, value * 1000.0)
            kotlin.math.abs(value) < 1.0 -> "%.1f cm".format(java.util.Locale.US, value * 100.0)
            else -> "%.3f m".format(java.util.Locale.US, value)
        }

    private fun accuracyPairDisplay(horizontalM: Double?, verticalM: Double?): String =
        if (horizontalM != null && verticalM != null) {
            "${accuracyMetersDisplay(horizontalM)} / ${accuracyMetersDisplay(verticalM)}"
        } else {
            "n/a"
        }

    private fun distanceDisplay(valueMeters: Double?): String =
        if (valueMeters == null) {
            "n/a"
        } else if (valueMeters >= 1000.0) {
            "%.3f km".format(java.util.Locale.US, valueMeters / 1000.0)
        } else {
            "%.3f m".format(java.util.Locale.US, valueMeters)
        }

    private fun satelliteDisplay(used: Int?, inView: Int?): String =
        when {
            used == null && inView == null -> "n/a"
            inView == null -> used.toString()
            used == null -> "n/a / $inView"
            else -> "$used / $inView"
        }

    private fun dopPairDisplay(hdop: Double?, vdop: Double?): String =
        when {
            hdop == null && vdop == null -> "n/a"
            vdop == null -> "%.1f / n/a".format(java.util.Locale.US, hdop)
            hdop == null -> "n/a / %.1f".format(java.util.Locale.US, vdop)
            else -> "%.1f / %.1f".format(java.util.Locale.US, hdop, vdop)
        }

    private fun bytesDisplay(bytes: Long): String =
        when {
            bytes < 1000 -> "$bytes B"
            bytes < 1_000_000 -> "%.1f kB".format(java.util.Locale.US, bytes / 1000.0)
            bytes < 1_000_000_000 -> "%.1f MB".format(java.util.Locale.US, bytes / 1_000_000.0)
            else -> "%.1f GB".format(java.util.Locale.US, bytes / 1_000_000_000.0)
        }

    private fun ntripRatesDisplay(): String {
        val elapsedSeconds = ((System.currentTimeMillis() - ntripRateWindowStartedAtMillis).coerceAtLeast(1L)) / 1000.0
        return "${rateDisplay(ntripRateWindowCorrectionBytes / elapsedSeconds)} from NTRIP / " +
            "${rateDisplay(ntripRateWindowTxBytes / elapsedSeconds)} to rover"
    }

    private fun rateDisplay(bytesPerSecond: Double): String =
        when {
            bytesPerSecond < 1000.0 -> "%.0f B/s".format(java.util.Locale.US, bytesPerSecond)
            bytesPerSecond < 1_000_000.0 -> "%.1f kB/s".format(java.util.Locale.US, bytesPerSecond / 1000.0)
            else -> "%.1f MB/s".format(java.util.Locale.US, bytesPerSecond / 1_000_000.0)
        }

    private fun baselineDisplay(roverLatDeg: Double?, roverLonDeg: Double?, baseLatDeg: Double?, baseLonDeg: Double?): String? {
        if (roverLatDeg == null || roverLonDeg == null || baseLatDeg == null || baseLonDeg == null) {
            return null
        }
        return distanceDisplay(haversineMeters(roverLatDeg, roverLonDeg, baseLatDeg, baseLonDeg))
    }

    private fun haversineMeters(lat1Deg: Double, lon1Deg: Double, lat2Deg: Double, lon2Deg: Double): Double {
        val radiusM = 6_371_000.0
        val lat1 = Math.toRadians(lat1Deg)
        val lat2 = Math.toRadians(lat2Deg)
        val dLat = Math.toRadians(lat2Deg - lat1Deg)
        val dLon = Math.toRadians(lon2Deg - lon1Deg)
        val a = sin(dLat / 2.0) * sin(dLat / 2.0) +
            cos(lat1) * cos(lat2) * sin(dLon / 2.0) * sin(dLon / 2.0)
        return radiusM * 2.0 * atan2(sqrt(a), sqrt(1.0 - a))
    }

    private fun classifyStartError(error: Throwable): RecordingErrorCategory {
        val message = error.message.orEmpty()
        return when {
            message.contains("USB", ignoreCase = true) -> RecordingErrorCategory.USB
            message.contains("SAF", ignoreCase = true) -> RecordingErrorCategory.STORAGE
            message.contains("storage", ignoreCase = true) -> RecordingErrorCategory.STORAGE
            message.contains("NTRIP", ignoreCase = true) -> RecordingErrorCategory.NTRIP
            message.contains("command", ignoreCase = true) -> RecordingErrorCategory.RECEIVER_COMMAND
            else -> RecordingErrorCategory.SERVICE_LIFECYCLE
        }
    }

    private fun awaitCaptureDrain(current: () -> Boolean) {
        // The sole RX reader drains throughout initialization; the baud owner only waits.
        val deadline = SystemClock.elapsedRealtime() + PROFILE_DRAIN_MILLIS
        while (current()) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return
            if (!sessionCancellation.awaitDelay(minOf(remaining, 50L))) break
        }
        throw ReceiverOperationCancelledException()
    }

    private fun openSessionWriters(intent: Intent, storage: ObservationStorage, indexedCorrections: Boolean,
        onSessionCreated: (String) -> Unit = {}): OpenedRecordingSession =
        try {
            openSessionWritersUnchecked(intent, storage, indexedCorrections, onSessionCreated)
        } catch (error: ReceiverOperationCancelledException) {
            throw error
        } catch (error: RawRecordingStorageException) {
            throw error
        } catch (error: Throwable) {
            throw RawRecordingStorageException("Unable to open recording session storage.", error,
                artifact = (error as? SessionWriterOpenException)?.artifact ?: "session-directory",
                operation = (error as? SessionWriterOpenException)?.operation ?: "open")
        }

    private fun openSessionWritersUnchecked(intent: Intent, storage: ObservationStorage, indexedCorrections: Boolean,
        onSessionCreated: (String) -> Unit): OpenedRecordingSession {
        val sessionName = createSessionName()
        val solutionFiles = sessionSolutionFiles(intent, storage == ObservationStorage.RAW)
        val filePlan = (if (storage == ObservationStorage.RAW) SessionFilePlan.raw(solutionFiles, indexedCorrections)
            else SessionFilePlan.solutionOnly(solutionFiles)).deferAdvisoryOpens()
        return if (intent.getStringExtra(EXTRA_STORAGE_KIND) == "SAF_TREE") {
            val treeUriText = intent.getStringExtra(EXTRA_STORAGE_TREE_URI)
                ?.takeIf { it.isNotBlank() }
                ?: error("SAF storage profile selected but no tree URI was supplied.")
            require(hasPersistedSafWritePermission(treeUriText)) {
                "SAF storage profile selected but Android has no persisted write permission for the tree."
            }
            val safWriters = SafRecordingSessionWriters.open(
                resolver = contentResolver,
                treeUri = Uri.parse(treeUriText),
                sessionName = sessionName,
                onSessionCreated = { onSessionCreated(it.toString()) },
                filePlan = filePlan,
            )
            OpenedRecordingSession(
                displayPath = safWriters.sessionUri.toString(),
                writers = safWriters,
            )
        } else {
            val directory = createSessionDirectory(sessionName)
            onSessionCreated(directory.toString())
            OpenedRecordingSession(
                displayPath = directory.toString(),
                writers = PathRecordingSessionWriters.open(directory, filePlan = filePlan),
            )
        }
    }

    private fun sessionSolutionFiles(intent: Intent, savesObservations: Boolean): Set<SessionArtifactFile> = buildSet {
        add(SessionArtifactFile.QUALITY_LIVE_JSONL)
        if (savesObservations) {
            add(SessionArtifactFile.RTCM_EXTRACTED_RTCM3)
            add(SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3)
            add(SessionArtifactFile.CORRECTION_INPUT_RTCM3)
        }
        if (intent.getBooleanExtra(EXTRA_EXPORT_NMEA, true)) add(SessionArtifactFile.RECEIVER_SOLUTION_NMEA)
        if (intent.getBooleanExtra(EXTRA_EXPORT_JSON_SOLUTION, true)) {
            add(SessionArtifactFile.RECEIVER_SOLUTION_JSONL)
            if (savesObservations) add(SessionArtifactFile.RECEIVER_PPP_SOLUTION_JSONL)
        }
        if (intent.getBooleanExtra(EXTRA_RTKLIB_ENABLED, false)) {
            add(SessionArtifactFile.RTKLIB_STATUS_JSONL)
            if (intent.getBooleanExtra(EXTRA_RTKLIB_OUTPUT_NMEA, false)) add(SessionArtifactFile.RTKLIB_SOLUTION_NMEA)
            if (intent.getBooleanExtra(EXTRA_RTKLIB_OUTPUT_POS, false)) add(SessionArtifactFile.RTKLIB_SOLUTION_POS)
        }
    }

    private fun createSessionName(): String =
        "session-${Instant.now().toString().replace(':', '-')}-${UUID.randomUUID()}"

    private fun createSessionDirectory(sessionName: String): Path {
        val root = getExternalFilesDir("sessions") ?: filesDir.resolve("sessions")
        val directory = root.resolve(sessionName)
        return directory.toPath()
    }

    private fun isStorageWritableForStart(intent: Intent): Boolean =
        if (intent.getStringExtra(EXTRA_STORAGE_KIND) == "SAF_TREE") {
            val treeUriText = intent.getStringExtra(EXTRA_STORAGE_TREE_URI)?.takeIf { it.isNotBlank() }
            treeUriText != null && hasPersistedSafWritePermission(treeUriText)
        } else {
            runCatching {
                val root = getExternalFilesDir("sessions") ?: filesDir.resolve("sessions")
                root.exists() || root.mkdirs()
            }.getOrDefault(false)
        }

    private fun hasPersistedSafWritePermission(treeUri: String): Boolean =
        contentResolver.persistedUriPermissions.any { permission ->
            permission.uri.toString() == treeUri && permission.isWritePermission
        }

    private fun ntripSessionMetadata(intent: Intent): NtripSessionMetadata? {
        if (!intent.getBooleanExtra(EXTRA_NTRIP_ENABLED, false)) {
            return null
        }
        val host = intent.getStringExtra(EXTRA_NTRIP_HOST).orEmpty()
        val mountpoint = intent.getStringExtra(EXTRA_NTRIP_MOUNTPOINT).orEmpty()
        if (host.isBlank() || mountpoint.isBlank()) {
            return null
        }
        return NtripSessionMetadata(
            casterHost = host,
            casterPort = validatePort(intent.getIntExtra(EXTRA_NTRIP_PORT, 2101)),
            mountpoint = mountpoint,
            usernamePresent = !intent.getStringExtra(EXTRA_NTRIP_USERNAME).isNullOrBlank(),
            ggaUploadEnabled = !intent.getStringExtra(EXTRA_NTRIP_GGA).isNullOrBlank(),
            secretRef = intent.getStringExtra(EXTRA_NTRIP_SECRET_REF)?.takeIf { it.isNotBlank() },
            protocol = intent.getStringExtra(EXTRA_NTRIP_PROTOCOL_POLICY),
            finalStatus = null,
        )
    }

    private fun acquireWakeLock() {
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RtkCollector:Recording").also {
            it.setReferenceCounted(false)
            it.acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    private fun releaseReceiverConnectionLease() {
        receiverConnectionLease?.close()
        receiverConnectionLease = null
    }

    private var recordingChannelReady = false

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "RtkCollector recording", NotificationManager.IMPORTANCE_LOW),
            )
        }
        recordingChannelReady = true
    }

    private fun notification(text: String): Notification = RecordingNotificationRuntime.notification(this, text,
        alarmGeneration.takeIf { !running.get() && alarmLastDesired.terminalAlertPending })

    private fun publishRecordingNotification(text: String, terminalGeneration: Long?) {
        if (alarmDestroyed) return
        routineNotificationDelivery?.offer(RecordingNotificationUpdate(notificationEpoch,
            notificationRevision.incrementAndGet(), text, terminalGeneration))
    }

    private fun updateForegroundNotification(force: Boolean = false) {
        if (!running.get() && !force) return
        val terminal = !running.get() && alarmLastDesired.terminalAlertPending
        val text = if (terminal) "Recording stopped. Alarm active." else recordingNotificationText(state)
        val now = System.currentTimeMillis()
        val becameActive = lastNotificationText == "Starting recording" && text.startsWith("Recording in progress")
        if (!force && text == lastNotificationText) {
            return
        }
        if (!force && !becameActive && now - lastNotificationUpdateAtMillis < NOTIFICATION_UPDATE_INTERVAL_MILLIS) {
            return
        }
        lastNotificationText = text
        lastNotificationUpdateAtMillis = now
        publishRecordingNotification(text, alarmGeneration.takeIf { terminal })
    }

    private fun recordRuntimeDiagnostic(
        category: DiagnosticCategory,
        severity: String,
        message: () -> String,
        attributes: () -> Map<String, String> = { emptyMap() },
        code: DiagnosticCode? = null,
    ) {
        runCatching {
            val required = when (severity) { "DEBUG" -> DiagnosticLevel.DEBUG; "INFO" -> DiagnosticLevel.VERBOSE; else -> DiagnosticLevel.MINIMAL }
            if (!currentDiagnosticLevel().includes(required)) return
            runtimeDiagnostics.record(
                RuntimeDiagnosticRecord(
                    timestampMillis = System.currentTimeMillis(),
                    category = category,
                    severity = severity,
                    message = message(),
                    attributes = attributes(),
                    code = code?.wireCode ?: "runtime-diagnostic",
                ), required,
            )
        }
    }

    private fun recordSessionEvent(type: String, message: String) {
        runCatching {
            activeEventSink?.recordEvent(
                CaptureEvent(
                    timestamp = Instant.now().toString(),
                    type = type,
                    message = message,
                ),
            )
        }
    }

    private fun recordPerformanceDiagnosticIfDue(mockIntervalMs: Long?) {
        runCatching {
            if (!performanceMonitoringEnabled) return
            val now = System.currentTimeMillis()
            performanceDiagnostics.recordIfDue(now) {
                val runtime = Runtime.getRuntime()
                PerformanceDiagnosticSample(
                    timestampMillis = now,
                    receiverRxBytes = state.receiverRxBytes,
                    correctionInputBytes = state.correctionInputBytes,
                    txToReceiverBytes = state.txToReceiverBytes,
                    sessionTotalBytes = state.sessionTotalBytes,
                    heapUsedBytes = runtime.totalMemory() - runtime.freeMemory(),
                    heapMaxBytes = runtime.maxMemory(),
                    threadCount = Thread.activeCount(),
                    mockLastIntervalMs = mockIntervalMs,
                )
            }
        }
    }

    private fun RecordingErrorCategory.toDiagnosticCategory(): DiagnosticCategory =
        when (this) {
            RecordingErrorCategory.NONE -> DiagnosticCategory.APP
            RecordingErrorCategory.USB -> DiagnosticCategory.USB
            RecordingErrorCategory.STORAGE -> DiagnosticCategory.STORAGE
            RecordingErrorCategory.NTRIP -> DiagnosticCategory.NTRIP
            RecordingErrorCategory.RECEIVER_COMMAND -> DiagnosticCategory.RECEIVER_COMMAND
            RecordingErrorCategory.PARSER_EXPORT -> DiagnosticCategory.SERVICE
            RecordingErrorCategory.SERVICE_LIFECYCLE -> DiagnosticCategory.SERVICE
        }

    private fun broadcastState() {
        val caller = Thread.currentThread()
        if (caller === captureThread) {
            val epoch = dashboardPublicationEpoch.get()
            val transition = state
            captureDashboard.transition(caller) { publishDashboardSafely(transition, epoch) }
        } else if (caller === receiverWatchdogThread) queueReceiverDashboard()
        else publishDashboardSafely()
    }

    private fun queueReceiverDashboard() {
        captureThread?.let(captureDashboard::offer)
    }

    private val dashboardDiagnosticOwner = OperatorDiagnosticOwner()

    private fun publishDashboardSafely(
        transition: RecordingServiceState? = null,
        epoch: Long = dashboardPublicationEpoch.get(),
    ) {
        try {
            if (epoch != dashboardPublicationEpoch.get()) return
            if (transition != null) sendDashboard(transition, epoch) else publishDashboard(epoch)
        } catch (failure: Exception) {
            runCatching {
                runtimeDiagnostics.report(dashboardDiagnosticOwner.event(epoch, DiagnosticCode.DASHBOARD_PUBLICATION_FAILED,
                    DiagnosticSeverity.WARNING, operatorFailureCause(failure)), DiagnosticLevel.VERBOSE)
            }
        }
    }

    private fun publishDashboard(epoch: Long) {
        casterUploadController?.let { uploader ->
            val snapshot = uploader.snapshot()
            val generation = boundUploadAlarm?.takeIf { it.controller === uploader }?.generation ?: -1L
            state = state.withCasterUploadSnapshot(snapshot, generation)
        }
        val rtklibOwner = committedRtklib()
        val rtklib = rtklibOwner?.snapshot()
        val outputs = liveSolutionWriters?.health().orEmpty()
        val activeSolverState = rtklib?.takeIf { rtklibOwner === committedRtklib() }?.state
        updateSolutionSavingHealth(outputs, activeSolverState)
        // The worker can record FAILED before native or output close returns.
        // The advisory snapshot does not wait on that cleanup.
        if (activeSolverState == RtklibEngineState.FAILED && rtklib != null) runCatching {
            if (correctionSolverStart == null) {
                standaloneSolverObserver?.takeIf { it.worker === rtklibOwner }?.publish?.invoke(rtklib)
            } else {
                correctionSolver?.takeIf { it.worker === rtklibOwner }?.publishCommittedSnapshot?.invoke()
            }
        }
        if (rtklib != null) synchronized(rtklibPresentationLock) {
            if (rtklibOwner !== committedRtklib()) return@synchronized
            val snapshot = rtklib
            val solution = snapshot.latestSolution
            val candidate = solution?.let { RtklibSolutionCandidateMapper.toCandidate(it, activeReceiverFamily) }
            if (candidate == null) solutionCandidates.remove("RTKLIB")
            solution?.let { rtklibSolution ->
                candidate?.let { solutionCandidates[it.sourceId] = it }
                offerSatelliteMonitorObservations(
                    engines = listOf(SatelliteMonitorEngine.RTKLIB),
                    source = SatelliteMonitorSource.SOLUTION,
                    receivedAtEpochMillis = rtklibSolution.timestampMillis,
                    observations = rtklibSolution.satelliteUsages.mapNotNull { usage ->
                        usage.toRtklibMonitorObservation(rtklibSolution.timestampMillis)
                    },
                )
            }
            state = state.copy(
                rtklibState = snapshot.state.name,
                rtklibLastError = snapshot.lastError ?: state.rtklibLastError,
                rtklibFixClass = solution?.fixClass?.name ?: "n/a",
                rtklibSolutionAgeMs = solution?.timestampMillis?.let { timestamp ->
                    (System.currentTimeMillis() - timestamp).coerceAtLeast(0L)
                },
                rtklibLatLon = latLonDisplay(solution?.latDeg, solution?.lonDeg),
                rtklibEllipsoidalHeight = metersDisplay(solution?.ellipsoidalHeightM),
                rtklibAccuracyHv = accuracyPairDisplay(solution?.horizontalAccuracyM, solution?.verticalAccuracyM),
                rtklibRoverQueueBytes = snapshot.roverQueueBytes,
                rtklibCorrectionQueueBytes = snapshot.correctionQueueBytes,
                rtklibDroppedRoverBytes = snapshot.droppedRoverBytes + (activeRecorder?.correctionIngress?.droppedRoverBytes() ?: 0L),
                rtklibDroppedCorrectionBytes = snapshot.droppedCorrectionBytes,
                rtklibDecodedRoverEpochs = snapshot.decodedRoverEpochs,
                rtklibDecodedCorrectionMessages = snapshot.decodedCorrectionMessages,
                rtklibOutputNmeaLines = outputs[SessionArtifactFile.RTKLIB_SOLUTION_NMEA]?.written ?: 0L,
                rtklibOutputPosLines = outputs[SessionArtifactFile.RTKLIB_SOLUTION_POS]?.written ?: 0L,
            )
        }
        if (running.get() && state.lifecycle == RecordingLifecycleState.RECORDING) {
            val now = System.currentTimeMillis()
            applyTickStateDelta(BestSolutionTickLogic.compute(currentSolutionEvidence(now), now, screenSolutionPolicy), now)
        }
        sendDashboard(state, epoch)
    }

    private fun SessionArtifactFile.isReceiverSolution(): Boolean =
        this == SessionArtifactFile.RECEIVER_SOLUTION_NMEA ||
            this == SessionArtifactFile.RECEIVER_SOLUTION_JSONL ||
            this == SessionArtifactFile.RECEIVER_PPP_SOLUTION_JSONL

    private fun solutionPaths(outputs: Map<SessionArtifactFile, SolutionWriterHealth>, solverRecoverable: Boolean) =
        outputs.mapNotNull { (file, writer) ->
            when (file) {
                SessionArtifactFile.RTKLIB_SOLUTION_POS, SessionArtifactFile.RTKLIB_SOLUTION_NMEA ->
                    SolutionPath(file, writer.usable, solverRecoverable)
                SessionArtifactFile.RECEIVER_SOLUTION_NMEA, SessionArtifactFile.RECEIVER_SOLUTION_JSONL,
                SessionArtifactFile.RECEIVER_PPP_SOLUTION_JSONL -> SolutionPath(file, writer.usable,
                    producerRecoverable = !receiverSolutionFramingUnavailable,
                    producerTemporarilyUnavailable = receiverSolutionFramingUnavailable)
                else -> null
            }
        }

    private fun updateSolutionSavingHealth(outputs: Map<SessionArtifactFile, SolutionWriterHealth>, rtklibState: RtklibEngineState?) {
        if (!running.get() || state.lifecycle != RecordingLifecycleState.RECORDING) return
        val health = solutionRecordingHealth ?: return
        val replaceable = correctionSolverStart != null
        val assessment = health.observe(solutionPaths(outputs,
            rtklibProducerCanRecover(rtklibState, waitingForCorrectionOwner = replaceable)),
            replacementSolverPossible = replaceable)
        val failedFiles = assessment.failedFiles.map { it.fileName }
        if (state.failedSolutionFiles == failedFiles && state.solutionSavingFailed == assessment.recordingFailed) return
        val (generation, newlyShownFailure, newlyUnavailableArtifact) = synchronized(runtimeLock) {
            if (health !== solutionRecordingHealth || !running.get() ||
                state.lifecycle != RecordingLifecycleState.RECORDING) return
            val newlyShownFailure = assessment.recordingFailed && !state.solutionSavingFailed
            val newlyUnavailableArtifact = failedFiles.any { it !in state.failedSolutionFiles }
            state = state.copy(
                solutionSavingFailed = assessment.recordingFailed,
                solutionSavingGeneration = alarmGeneration.takeIf { assessment.recordingFailed } ?: -1,
                failedSolutionFiles = failedFiles,
            )
            if (newlyShownFailure) sessionDiagnostics?.record("solution-saving-failed", NO_POSITIONS_SAVING_MESSAGE,
                critical = true, fields = mapOf("artifacts" to failedFiles.joinToString()))
            Triple(alarmGeneration, newlyShownFailure, newlyUnavailableArtifact)
        }
        if (newlyShownFailure) {
            serviceDiagnostic(DiagnosticCode.SOLUTION_SAVING_LOST, DiagnosticSeverity.ERROR, DiagnosticCause.UNAVAILABLE)
            alarmController?.post(AlarmCommand.CauseRaised(generation, RecordingAlarmEvidence.SOLUTION_SAVING,
                NO_POSITIONS_SAVING_MESSAGE, SystemClock.elapsedRealtime()))
            if (health === solutionRecordingHealth) updateForegroundNotification(force = true)
        } else if (newlyUnavailableArtifact) {
            serviceDiagnostic(DiagnosticCode.SOLUTION_ARTIFACT_UNAVAILABLE, DiagnosticSeverity.WARNING,
                DiagnosticCause.UNAVAILABLE, DiagnosticLevel.VERBOSE)
        }
    }

    private data class DashboardPublication(
        val epoch: Long, val sequence: Long, val setup: SetupBridgeState?,
        val mock: ScopedMockGpsStatus, val receipt: SetupBridgeReceipt?,
    )

    private fun dashboardPublication(recording: Boolean, epoch: Long): DashboardPublication? {
        val setup = RecordingSetupBridge.current()
        return synchronized(mockAdmissionLock) {
            if (epoch != dashboardPublicationEpoch.get()) return null
            val session = mockSession
            val request = session?.accepted ?: session?.initial
            val cached = cachedMockStatus
            val scoped = if (setup == null) {
                // Null setup is idle, never a match for a previously live lease.
                if (recording || session != null) return null
                cached.forScope(null, null)
            } else {
                if (setup.sessionId != activeSetupSessionId) return null
                if (request == null) {
                    if (recording || state.lifecycle != RecordingLifecycleState.STARTING) return null
                    ScopedMockGpsStatus()
                } else {
                    if (request.sessionId != setup.sessionId || request.revision > setup.revision ||
                        request.enabled != setup.mockEnabled || request.rateHz != setup.mockRateHz
                    ) return null
                    val generation = session?.feed?.generation()
                    if (session != null && session.accepted == null) {
                        ScopedMockGpsStatus(request, generation, session.unavailableStatus())
                    } else cached.forScope(request, generation)
                }
            }
            val receipt = lastSetupReceipt?.takeIf { setup?.sessionId == it.sessionId && setup.revision == it.revision }
            DashboardPublication(epoch, dashboardPublicationSequence.incrementAndGet(), setup, scoped, receipt)
        }
    }

    private fun sendDashboard(state: RecordingServiceState, epoch: Long) {
        val publication = dashboardPublication(state.running, epoch) ?: return
        val handover = correctionHandoverPresentation()
        val satelliteMonitor = satelliteMonitorBroadcastPayload()
        val setup = publication.setup
        val mockStatus = publication.mock
        val transferError = state.correlatedTransferError()?.takeIf { it.generation == alarmGeneration }
        val discoveryRover = if (state.running && activeSessionMetadata?.mode == SessionMode.ROVER &&
            setup?.sessionId == activeSetupSessionId && !usbRecoveryNeeded.get()) {
            val now = System.currentTimeMillis()
            BestSolutionSelector.select(currentSolutionEvidence(now), now, policy = screenSolutionPolicy)
                ?.takeIf { it.isFresh && it.ageMillis >= 0L && it.fixClass != FixClass.NONE }
        } else null
        val intent =
            Intent(ACTION_STATE).apply {
                setPackage(packageName)
                putAlarmState()
                putExtra(EXTRA_STATE_PUBLICATION_EPOCH, publication.epoch)
                putExtra(EXTRA_STATE_PUBLICATION_SEQUENCE, publication.sequence)
                putExtra(EXTRA_STATE_SETUP_SESSION_ID, setup?.sessionId)
                putExtra(EXTRA_STATE_SETUP_REVISION, setup?.revision ?: -1L)
                discoveryRover?.let {
                    putExtra(EXTRA_STATE_DISCOVERY_ROVER_LAT, it.latDeg)
                    putExtra(EXTRA_STATE_DISCOVERY_ROVER_LON, it.lonDeg)
                    putExtra(EXTRA_STATE_DISCOVERY_ROVER_RECEIPT, SystemClock.elapsedRealtime() - it.ageMillis)
                }
                putExtra(EXTRA_STATE_SETUP_REQUEST_ID, publication.receipt?.requestId)
                putExtra(EXTRA_STATE_SETUP_ACCEPTED, publication.receipt?.accepted ?: false)
                putExtra(EXTRA_STATE_SETUP_MESSAGE, publication.receipt?.message)
                putExtra(EXTRA_STATE_RUNNING, state.running)
                putExtra(EXTRA_STATE_WORKFLOW_LABEL, state.workflowLabel)
                putExtra(EXTRA_STATE_RECEIVER_LABEL, state.receiverLabel)
                putExtra(EXTRA_STATE_RECEIVER_FAMILY, activeReceiverFamily)
                putExtra(EXTRA_STATE_STORAGE_LABEL, state.storageLabel)
                putExtra(EXTRA_STATE_SESSION_PATH, state.sessionPath)
                putExtra(EXTRA_STATE_RX_BYTES, state.receiverRxBytes)
                putExtra(EXTRA_STATE_RECEIVER_BYTES_RECEIVED, state.receiverBytesReceived)
                putExtra(EXTRA_STATE_OBSERVATION_STORAGE, state.observationStorage.name)
                putExtra(EXTRA_STATE_TX_BYTES, state.txToReceiverBytes)
                putExtra(EXTRA_STATE_CORRECTION_BYTES, state.correctionInputBytes)
                putExtra(EXTRA_STATE_NMEA_BYTES, state.nmeaBytes)
                putExtra(EXTRA_STATE_SESSION_TOTAL_BYTES, state.sessionTotalBytes)
                putExtra(EXTRA_STATE_SETTINGS_SET_LABEL, state.settingsSetLabel)
                putExtra(EXTRA_STATE_SETTINGS_COMMAND_PROFILE_LABEL, state.settingsCommandProfileLabel)
                putExtra(EXTRA_STATE_SETTINGS_BAUD_PROFILE_LABEL, state.settingsBaudProfileLabel)
                putExtra(EXTRA_STATE_SETTINGS_NTRIP_CASTER_PROFILE_LABEL, state.settingsNtripCasterProfileLabel)
                putExtra(EXTRA_STATE_SETTINGS_RECORDING_OUTPUT_PROFILE_LABEL, state.settingsRecordingOutputProfileLabel)
                putExtra(EXTRA_STATE_SETTINGS_STORAGE_PROFILE_LABEL, state.settingsStorageProfileLabel)
                putExtra(EXTRA_STATE_NTRIP, state.ntripState)
                putExtra(EXTRA_STATE_NTRIP_SWITCH_MESSAGE, handover.message)
                putExtra(EXTRA_STATE_NTRIP_SWITCH_PENDING, handover.pending)
                putExtra(EXTRA_STATE_NTRIP_HANDOVER_PHASE, handover.phase?.name)
                putExtra(EXTRA_STATE_NTRIP_TRANSPORT_MODE,
                    activeSetupSessionId?.let(RecordingSetupBridge::serviceDial)?.endpoint?.transport?.name)
                putExtra(EXTRA_STATE_UPLOAD_TRANSPORT_MODE,
                    activeCasterUploadSecurityPolicy?.transport?.name)
                putExtra(EXTRA_STATE_NTRIP_URL, state.ntripUrl)
                putExtra(EXTRA_STATE_NTRIP_TRANSFERRED, state.ntripTransferred)
                putExtra(EXTRA_STATE_NTRIP_RATES, state.ntripRates)
                putExtra(EXTRA_STATE_NTRIP_STATION_ID, state.ntripStationId)
                putExtra(EXTRA_STATE_NTRIP_BASE_LAT_LON, state.ntripBaseLatLon)
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_STATE, state.baseCasterUploadState)
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_URL, state.baseCasterUploadUrl)
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_BYTES, state.baseCasterUploadBytes)
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_DROPPED_BYTES, state.baseCasterUploadDroppedBytes)
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_LAST_ERROR, state.baseCasterUploadLastError)
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_BITRATE_KBPS, state.baseCasterUploadBitrateKbps)
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_RTCM_HZ, state.baseCasterUploadRtcmHz)
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_MESSAGE_RATES, state.baseCasterUploadMessageRates)
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_RETRY_MODE, state.baseCasterUploadRetryMode)
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_RETRY_DELAY_SECONDS, state.baseCasterUploadRetryDelaySeconds)
                putExtra(
                    EXTRA_STATE_BASE_CASTER_UPLOAD_CONSECUTIVE_FAILURES,
                    state.baseCasterUploadConsecutiveFailures,
                )
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_ENABLED, state.baseCasterUploadSafetyEnabled)
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_FORCED, state.baseCasterUploadSafetyForced)
                putExtra(
                    EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_MAX_BITRATE_KBPS,
                    state.baseCasterUploadSafetyMaxBitrateKbps,
                )
                putExtra(
                    EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_BITRATE_WINDOW_SECONDS,
                    state.baseCasterUploadSafetyBitrateWindowSeconds,
                )
                putExtra(
                    EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_MAX_SESSION_UPLOAD_MB,
                    state.baseCasterUploadSafetyMaxSessionUploadMb,
                )
                putExtra(
                    EXTRA_STATE_BASE_CASTER_UPLOAD_NO_DATA_TIMEOUT_SECONDS,
                    state.baseCasterUploadNoDataTimeoutSeconds,
                )
                putExtra(
                    EXTRA_STATE_BASE_CASTER_UPLOAD_STOP_AFTER_CONSECUTIVE_FAILURES,
                    state.baseCasterUploadStopAfterConsecutiveFailures,
                )
                putExtra(EXTRA_STATE_BASE_CASTER_UPLOAD_STOP_REASON, state.baseCasterUploadStopReason)
                putExtra(EXTRA_STATE_RTKLIB_STATE, state.rtklibState)
                putExtra(EXTRA_STATE_RTKLIB_ROUTE_PLAN, state.rtklibRoutePlan)
                putExtra(EXTRA_STATE_RTKLIB_SNAPSHOT_ID, state.rtklibSnapshotId)
                putExtra(EXTRA_STATE_RTKLIB_LAST_ERROR, state.rtklibLastError)
                putExtra(EXTRA_STATE_RTKLIB_FIX_CLASS, state.rtklibFixClass)
                putExtra(EXTRA_STATE_RTKLIB_SOLUTION_AGE_MS, state.rtklibSolutionAgeMs ?: -1L)
                putExtra(EXTRA_STATE_RTKLIB_LAT_LON, state.rtklibLatLon)
                putExtra(EXTRA_STATE_RTKLIB_ELLIPSOIDAL_HEIGHT, state.rtklibEllipsoidalHeight)
                putExtra(EXTRA_STATE_RTKLIB_ACCURACY_HV, state.rtklibAccuracyHv)
                putExtra(EXTRA_STATE_RTKLIB_ROVER_QUEUE_BYTES, state.rtklibRoverQueueBytes)
                putExtra(EXTRA_STATE_RTKLIB_CORRECTION_QUEUE_BYTES, state.rtklibCorrectionQueueBytes)
                putExtra(EXTRA_STATE_RTKLIB_DROPPED_ROVER_BYTES, state.rtklibDroppedRoverBytes)
                putExtra(EXTRA_STATE_RTKLIB_DROPPED_CORRECTION_BYTES, state.rtklibDroppedCorrectionBytes)
                putExtra(EXTRA_STATE_RTKLIB_DECODED_ROVER_EPOCHS, state.rtklibDecodedRoverEpochs)
                putExtra(EXTRA_STATE_RTKLIB_DECODED_CORRECTION_MESSAGES, state.rtklibDecodedCorrectionMessages)
                putExtra(EXTRA_STATE_RTKLIB_OUTPUT_NMEA_LINES, state.rtklibOutputNmeaLines)
                putExtra(EXTRA_STATE_RTKLIB_OUTPUT_POS_LINES, state.rtklibOutputPosLines)
                putExtra(EXTRA_STATE_SATELLITE_MONITOR_ENGINE, satelliteMonitor.engineLabel)
                putExtra(EXTRA_STATE_SATELLITE_MONITOR_SOURCES, satelliteMonitor.sources)
                putExtra(EXTRA_STATE_SATELLITE_MONITOR_GROUPS, satelliteMonitor.groups)
                putExtra(EXTRA_STATE_SATELLITE_MONITOR_MESSAGE, satelliteMonitor.message)
                putExtra(EXTRA_STATE_GGA_FIX_QUALITY, state.ggaFixQuality ?: -1)
                putExtra(EXTRA_STATE_BESTNAV_POSITION_TYPE, state.bestnavPositionType)
                putExtra(EXTRA_STATE_PPP_STATUS, state.pppStatus)
                putExtra(EXTRA_STATE_RECEIVER_RTK_STATUS, state.receiverRtkStatus)
                putExtra(EXTRA_STATE_RTK_POSITION_TYPE, state.rtkPositionType)
                putExtra(EXTRA_STATE_RTK_CALCULATE_STATUS, state.rtkCalculateStatus ?: -1)
                putExtra(EXTRA_STATE_RTK_CALCULATE_STATUS_DESCRIPTION, state.rtkCalculateStatusDescription)
                putExtra(EXTRA_STATE_RTCM_LAST_MESSAGE_ID, state.rtcmLastMessageId ?: -1)
                putExtra(EXTRA_STATE_RTCM_LAST_BASE_ID, state.rtcmLastBaseId ?: -1)
                putExtra(EXTRA_STATE_CORRECTION_LAST_UPDATED_AT, state.correctionLastUpdatedAtMillis ?: -1L)
                putExtra(EXTRA_STATE_LAT_LON, state.latLon)
                putExtra(EXTRA_STATE_ELLIPSOIDAL_HEIGHT, state.ellipsoidalHeight)
                putExtra(EXTRA_STATE_ALTITUDE, state.altitude)
                putExtra(EXTRA_STATE_BASE_CANDIDATE_LAT, state.baseCandidateLatDeg ?: Double.NaN)
                putExtra(EXTRA_STATE_BASE_CANDIDATE_LON, state.baseCandidateLonDeg ?: Double.NaN)
                putExtra(EXTRA_STATE_BASE_CANDIDATE_ELLIPSOIDAL_HEIGHT, state.baseCandidateEllipsoidalHeightM ?: Double.NaN)
                putExtra(EXTRA_STATE_BASE_CANDIDATE_MSL_ALTITUDE, state.baseCandidateMslAltitudeM ?: Double.NaN)
                putExtra(EXTRA_STATE_UTC_TIME, state.utcTime)
                putExtra(EXTRA_STATE_SATELLITES, state.satellites)
                putExtra(EXTRA_STATE_PDOP, state.pdop)
                putExtra(EXTRA_STATE_HDOP_VDOP, state.hdopVdop)
                putExtra(EXTRA_STATE_HORIZONTAL_ACCURACY, state.horizontalAccuracy)
                putExtra(EXTRA_STATE_VERTICAL_ACCURACY, state.verticalAccuracy)
                putExtra(EXTRA_STATE_LAT_ERROR, state.positionLatError)
                putExtra(EXTRA_STATE_LON_ERROR, state.positionLonError)
                putExtra(EXTRA_STATE_DIFFERENTIAL_AGE, state.differentialAge)
                putExtra(EXTRA_STATE_BASELINE, state.baseline)
                putExtra(EXTRA_STATE_RTCM_FRAMES, rtcmFrameCount())
                putExtra(EXTRA_STATE_ERROR, if (transferError != null) state.lastError?.let(::redactDiagnosticText) else state.lastError)
                transferError?.let { putExtra(EXTRA_STATE_ERROR_TRANSFER_INCIDENT, it.toWire()) }
                putExtra(EXTRA_STATE_SOLUTION_SAVING_FAILED, state.solutionSavingFailed)
                putExtra(EXTRA_STATE_SOLUTION_SAVING_GENERATION, state.solutionSavingGeneration)
                putExtra(EXTRA_STATE_FAILED_SOLUTION_FILES, state.failedSolutionFiles.toTypedArray())
                putExtra(EXTRA_STATE_LIFECYCLE, state.lifecycle.name)
                putExtra(EXTRA_STATE_ERROR_CATEGORY, state.errorCategory.name)
                putExtra(EXTRA_STATE_ERROR_SEVERITY, state.errorSeverity.name)
                putExtra(EXTRA_STATE_RAW_ACTIVE, state.rawRecordingActive)
                putExtra(EXTRA_STATE_CORRECTIONS_ACTIVE, state.correctionsActive)
                putExtra(EXTRA_STATE_UM980_FREQUENCY, state.um980Frequency)
                putExtra(EXTRA_STATE_UM980_MODE, state.um980Mode)
                putExtra(EXTRA_STATE_BEST_SOLUTION_SOURCE, state.bestSolutionSource)
                putExtra(EXTRA_STATE_BEST_SOLUTION_FIX, state.bestSolutionFix)
                putExtra(EXTRA_STATE_MOCK_LOCATION_SOLUTION_AGE_MS, mockStatus.status?.ageMs ?: -1L)
                putExtra(EXTRA_STATE_MOCK_LOCATION_SOURCE_ENGINE, mockStatus.status?.sourceEngine?.name)
                putExtra(EXTRA_STATE_BASE_AVERAGE_SUMMARY, state.baseAverageSummary)
                putExtra(EXTRA_STATE_BASE_AVERAGE_WARNING, state.baseAverageWarning)
                putExtra(EXTRA_STATE_BASE_AVERAGE_ACTIVE, state.baseAverageActive)
                putExtra(EXTRA_STATE_BASE_AVERAGE_LAT, state.baseAverageLatDeg ?: Double.NaN)
                putExtra(EXTRA_STATE_BASE_AVERAGE_LON, state.baseAverageLonDeg ?: Double.NaN)
                putExtra(EXTRA_STATE_BASE_AVERAGE_HEIGHT, state.baseAverageHeightM ?: Double.NaN)
                putExtra(EXTRA_STATE_BASE_AVERAGE_MSL_ALTITUDE, state.baseAverageMslAltitudeM ?: Double.NaN)
                putExtra(EXTRA_STATE_BASE_AVERAGE_SAMPLE_COUNT, state.baseAverageSampleCount)
                putExtra(EXTRA_STATE_MOCK_LOCATION_STATE,
                    if (mockStatus.phase == MockGpsPhase.OFF) "Disabled" else mockStatus.phase.name)
                putExtra(EXTRA_STATE_MOCK_LOCATION_INTERVAL_MS, mockStatus.status?.intervalMs ?: -1L)
                putExtra(EXTRA_STATE_MOCK_LOCATION_RATE_HZ,
                    mockStatus.request?.rateHz ?: RecordingPolicyProfile.DEFAULT_MOCK_LOCATION_RATE_HZ)
                putExtra(EXTRA_STATE_MOCK_GPS_ENABLED, mockStatus.request?.enabled == true)
                putExtra(EXTRA_STATE_MOCK_GPS_PHASE, mockStatus.phase.name)
                putExtra(EXTRA_STATE_MOCK_GPS_SESSION_ID, mockStatus.request?.sessionId)
                putExtra(EXTRA_STATE_MOCK_GPS_REVISION, mockStatus.request?.revision ?: -1L)
                putExtra(EXTRA_STATE_MOCK_GPS_GENERATION, mockStatus.generation ?: -1L)
                putExtra(EXTRA_STATE_MOCK_GPS_ISSUE, mockStatus.status?.issue?.name)
                putExtra(EXTRA_STATE_MOCK_GPS_RECOVERY_ACTION, mockStatus.status?.recoveryAction?.name)
                putExtra(EXTRA_STATE_MOCK_GPS_RECOVERY_TOKEN, mockStatus.status?.recoveryToken ?: -1L)
                putExtra(EXTRA_STATE_UBLOX_FREQUENCY, currentUbloxFrequency())
            }
        if (!isCurrentDashboardPublication(intent)) return
        sendBroadcast(intent)
        recordPerformanceDiagnosticIfDue(mockStatus.status?.intervalMs)
    }

    private fun broadcastRoutineState() {
        if (routineStateBroadcastRateLimiter.shouldBroadcast(SystemClock.elapsedRealtime())) {
            val caller = Thread.currentThread()
            if (caller === captureThread) captureDashboard.offer(caller) else publishDashboardSafely()
        }
    }

    private fun appendRtklibStatus(solutions: LiveSolutionWriters, snapshot: RtklibEngineSnapshot, generation: Long?) {
        solutions.offer(SessionArtifactFile.RTKLIB_STATUS_JSONL,
                """{"type":"rtklib-status","observedAtEpochMillis":${System.currentTimeMillis()},"solutionEpochMillis":${snapshot.latestSolution?.timestampMillis},"correctionGeneration":$generation,"state":"${snapshot.state.name.jsonEscape()}","fix":${snapshot.latestSolution?.fixClass?.name.jsonStringOrNull()},"latDeg":${snapshot.latestSolution?.latDeg ?: "null"},"lonDeg":${snapshot.latestSolution?.lonDeg ?: "null"},"ellipsoidalHeightM":${snapshot.latestSolution?.ellipsoidalHeightM ?: "null"},"horizontalAccuracyM":${snapshot.latestSolution?.horizontalAccuracyM ?: "null"},"verticalAccuracyM":${snapshot.latestSolution?.verticalAccuracyM ?: "null"},"decodedRoverEpochs":${snapshot.decodedRoverEpochs},"decodedCorrectionMessages":${snapshot.decodedCorrectionMessages},"serverCpuTimeMillis":${snapshot.serverCpuTimeMillis ?: "null"},"serverRoverObservationMessages":${snapshot.serverRoverObservationMessages},"serverBaseObservationMessages":${snapshot.serverBaseObservationMessages},"serverMissingObservationCount":${snapshot.serverMissingObservationCount},"droppedRoverBytes":${snapshot.droppedRoverBytes},"droppedCorrectionBytes":${snapshot.droppedCorrectionBytes},"warning":${snapshot.lastWarning.jsonStringOrNull()},"error":${snapshot.lastError.jsonStringOrNull()}}""",
        )
    }

    private fun satelliteMonitorBroadcastPayload(): SatelliteMonitorBroadcastPayload {
        val payload = satelliteMonitorController.compactPayload(
            engine = satelliteMonitorEngine(),
            nowEpochMillis = System.currentTimeMillis(),
        )
        return if (payload.groups.isBlank()) {
            payload.copy(message = satelliteMonitorUnavailableMessage())
        } else {
            payload
        }
    }

    private fun satelliteMonitorEngine(): SatelliteMonitorEngine =
        when (screenSolutionPolicy) {
            SolutionSourcePolicy.RTKLIB_ONLY -> SatelliteMonitorEngine.RTKLIB
            SolutionSourcePolicy.DEVICE_INTERNAL_ONLY -> SatelliteMonitorEngine.IN_DEVICE_RTK
            SolutionSourcePolicy.OFF -> SatelliteMonitorEngine.IN_DEVICE_RTK
            SolutionSourcePolicy.AUTO_BEST, SolutionSourcePolicy.RTKLIB_PREFERRED ->
                solutionCandidates[state.bestSolutionSource]?.engine
                    ?.toSatelliteMonitorEngine()
                    ?: if (state.bestSolutionSource.contains("RTKLIB", ignoreCase = true)) {
                        SatelliteMonitorEngine.RTKLIB
                    } else {
                        SatelliteMonitorEngine.IN_DEVICE_RTK
                    }
        }

    private fun SolutionEngine.toSatelliteMonitorEngine(): SatelliteMonitorEngine =
        when (this) {
            SolutionEngine.RTKLIB_REALTIME -> SatelliteMonitorEngine.RTKLIB
            SolutionEngine.DEVICE_INTERNAL,
            SolutionEngine.RECEIVER_PPP,
            SolutionEngine.GENERIC_NMEA,
            -> SatelliteMonitorEngine.IN_DEVICE_RTK
        }

    private fun satelliteMonitorUnavailableMessage(): String =
        satelliteMonitorUnavailableMessage(
            capability = activeSatelliteTelemetry,
            telemetryObserved = activeSatelliteTelemetryObserved,
        )

    private fun markSatelliteTelemetryObserved() {
        if (activeSatelliteTelemetry.isSupported) {
            activeSatelliteTelemetryObserved = true
        }
    }

    private fun recordBinaryFrequency(frame: ByteArray, frequencyTracker: Um980MessageFrequencyTracker) {
        val now = System.currentTimeMillis()
        val receiverNow = Um980BinaryParser.receiverTimestampMillis(frame)
        when (Um980BinaryParser.messageId(frame)) {
            12, 138 -> frequencyTracker.record(Um980MessageKind.OBSVM, now, receiverNow)
            142 -> frequencyTracker.record(Um980MessageKind.ADRNAV, now, receiverNow)
            509 -> frequencyTracker.record(Um980MessageKind.RTKSTATUS, now, receiverNow)
            1026 -> frequencyTracker.record(Um980MessageKind.PPPNAV, now, receiverNow)
            1041 -> frequencyTracker.record(Um980MessageKind.BESTSAT, now, receiverNow)
            2118 -> frequencyTracker.record(Um980MessageKind.BESTNAV, now, receiverNow)
        }
    }

    private fun parseUbloxAdvisory(
        record: ReceiverFramedRecord,
        nowMillis: Long,
        solutions: LiveSolutionWriters,
        exportNmea: Boolean,
        exportJsonSolution: Boolean,
        mockRead: MockAdvisoryRead,
        ubloxFrequencyTracker: UbloxMessageFrequencyTracker,
        requireValidPositionForExport: Boolean,
    ) {
        if (record.kind != "ubx" && record.kind != "nmea") return
        if (record.kind == "ubx") {
            when {
                record.bytes.getOrNull(2) == 0x01.toByte() && record.bytes.getOrNull(3) == 0x07.toByte() -> {
                    ubloxFrequencyTracker.record(UbloxMessageKind.NAV_PVT, nowMillis)
                    UbloxNavPvtParser.parse(record.bytes, nowMillis)?.let { telemetry ->
                        val deviceTime = MockDeviceTime.navPvt(record.bytes, telemetry.utcTime)
                        recordCorrectionRoverClock(mockRead, deviceTime)
                        val usablePosition = !requireValidPositionForExport || (
                            telemetry.utcTime != null &&
                                RecordingAlarmEvidence.validPosition(telemetry.latDeg, telemetry.lonDeg,
                                    telemetry.fixClass != null && telemetry.fixClass != FixClass.NONE)
                            )
                        if (exportJsonSolution && usablePosition) {
                            solutions.offer(SessionArtifactFile.RECEIVER_SOLUTION_JSONL, telemetry.toJson())
                        }
                        if (exportNmea && usablePosition) {
                            UbloxNmeaExporter.exportGga(telemetry)?.let { sentence ->
                                solutions.offer(SessionArtifactFile.RECEIVER_SOLUTION_NMEA, sentence)
                            }
                        }
                        applyPrimaryScreenCandidate(
                            telemetry.toSolutionCandidate(satellitesInView = freshUbloxSatellitesInView(nowMillis)),
                            nowMillis, "UBX-NAV-PVT", mockRead,
                            mockTime = { deviceTime },
                        )
                    }
                }
                record.bytes.getOrNull(2) == 0x02.toByte() && record.bytes.getOrNull(3) == 0x15.toByte() -> {
                    recordAlarmRoverReceipt(mockRead, record.bytes)
                    mockRead.recordRover(record.bytes, activeReceiverFamily, ::receivingRtklib)
                    ubloxFrequencyTracker.record(UbloxMessageKind.RAWX, nowMillis)
                    offerSatelliteMonitorObservations(
                        engines = receiverObservationMonitorEngines(),
                        source = SatelliteMonitorSource.ROVER,
                        receivedAtEpochMillis = nowMillis,
                        observations = UbloxRawxParser.parse(record.bytes, nowMillis),
                    )
                }
                record.bytes.getOrNull(2) == 0x02.toByte() && record.bytes.getOrNull(3) == 0x13.toByte() ->
                    ubloxFrequencyTracker.record(UbloxMessageKind.SFRBX, nowMillis)
                record.bytes.getOrNull(2) == 0x0D.toByte() && record.bytes.getOrNull(3) == 0x03.toByte() ->
                    ubloxFrequencyTracker.record(UbloxMessageKind.TM2, nowMillis)
                record.bytes.getOrNull(2) == 0x01.toByte() && record.bytes.getOrNull(3) == 0x35.toByte() -> {
                    ubloxFrequencyTracker.record(UbloxMessageKind.NAV_SAT, nowMillis)
                    UbloxNavSatParser.parse(record.bytes, nowMillis)?.let { telemetry ->
                        markSatelliteTelemetryObserved()
                        offerSatelliteMonitorObservations(
                            engines = listOf(SatelliteMonitorEngine.IN_DEVICE_RTK),
                            source = SatelliteMonitorSource.SOLUTION,
                            receivedAtEpochMillis = nowMillis,
                            observations = telemetry.satelliteSignalObservations,
                        )
                        lastUbloxNavSat = nowMillis to telemetry.satellitesInView
                    }
                }
                record.bytes.getOrNull(2) == 0x01.toByte() && record.bytes.getOrNull(3) == 0x04.toByte() -> {
                    ubloxFrequencyTracker.record(UbloxMessageKind.NAV_DOP, nowMillis)
                    UbloxNavDopParser.parse(record.bytes, nowMillis)?.let { telemetry ->
                        state = state.copy(
                            pdop = "%.1f".format(java.util.Locale.US, telemetry.pdop),
                            vdop = telemetry.vdop,
                            hdopVdop = dopPairDisplay(telemetry.hdop, telemetry.vdop),
                        )
                    }
                }
            }
        }
        if (record.kind == "nmea") {
            val fixes = runCatching { sharedNmeaGgaParser.accept(record.bytes) }
                .getOrDefault(emptyList())
            fixes.forEach { fix ->
                ubloxFrequencyTracker.record(UbloxMessageKind.GGA, nowMillis)
                if (ReceiverNavigationLayout.completeNmea(record.bytes, record.text)) {
                    applyPrimaryScreenCandidate(fix.toCandidate("ublox", nowMillis), nowMillis, "NMEA-GGA", mockRead)
                }
            }
        }
        ubloxFrequencyDisplay = nowMillis to ubloxFrequencyTracker.display(nowMillis)
    }

    private fun currentUbloxFrequency(nowMillis: Long = System.currentTimeMillis()): String =
        ubloxFrequencyDisplay?.takeIf { nowMillis - it.first in 0 until 5_000L }?.second
            ?: DEFAULT_UBLOX_FREQUENCY_DISPLAY

    private fun freshUbloxSatellitesInView(nowMillis: Long): Int? =
        lastUbloxNavSat?.takeIf { nowMillis - it.first in 0..UBLOX_NAV_SAT_FRESH_MILLIS }?.second

    private fun applyTickStateDelta(
        delta: BestSolutionStateDelta,
        nowMillis: Long,
    ) {
        state = state.applyBestSolutionDisplayDelta(
            delta = delta,
            ubloxFrequency = currentUbloxFrequency(nowMillis),
            formatLatLon = ::latLonDisplay,
            formatMeters = ::metersDisplay,
            formatSatellites = ::satelliteDisplay,
        )
    }

    private fun applyPrimaryScreenCandidate(
        candidate: org.rtkcollector.core.solution.SolutionCandidate?,
        nowMillis: Long,
        sourceId: String,
        mockRead: MockAdvisoryRead,
        mockTime: () -> MockDeviceTime? = { null },
        onAdmitted: () -> Unit = {},
    ) {
        // Only decoded device navigation (GGA, BESTNAV or NAV-PVT) reaches here.
        // VERSION replies, NTRIP and RTKLIB output cannot clear the loss episode.
        val read = mockRead.context
        val receipt = mockRead.receiverFrameReceivedMillis
        val age = receipt?.let { SystemClock.elapsedRealtime() - it }
        val fresh = age != null && age in 0L..5_000L
        if (!publishReceiverHealth(read.origin) {
            val owner = receiverRead
            val admitted = read.admission
            if (owner != null && admitted != null && admitted.usbGeneration == owner.physicalGeneration &&
                owner.verification.proof.hasPositionHandoff()) {
                owner.livePositionOrder.observe(sourceId, mockRead.checkedFrameEnd ?: admitted.rxEnd)
            }
            if (receipt == null || age == null || age !in 0L..5_000L) return@publishReceiverHealth
            onAdmitted()
            if (candidate == null) {
                solutionCandidates.remove(sourceId)
                receiverSolutionReceipts.remove(sourceId)
            }
            else {
                solutionCandidates[candidate.sourceId] = candidate
                receiverSolutionReceipts[candidate.sourceId] = candidate to receipt
                offerAlarmPosition(candidate, receipt)
            }
        }) return
        if (candidate != null) mockRead.offer(candidate, mockTime, fresh = fresh)
        if (!fresh || age == null) return
        val receivedCandidate = candidate?.copy(updatedAtMillis = nowMillis - age)
        if (isPrimaryScreenSource(sourceId, activeReceiverFamily)) {
            val result = synchronized(coordinateAveragingController) {
                if (running.get()) {
                    coordinateAveragingController.onPrimarySolution(receivedCandidate, nowMillis)
                        ?.also(::updateCoordinateAverageState)
                } else null
            }
            reportAverageRejection(result)
        }
        applyTickStateDelta(BestSolutionTickLogic.compute(currentSolutionEvidence(nowMillis), nowMillis, screenSolutionPolicy), nowMillis)
    }

    private fun startCoordinateAveraging() {
        val result = synchronized(coordinateAveragingController) {
            if (!running.get()) {
                coordinateAveragingController.endSession()
                updateCoordinateAverageState(null)
                state = state.copy(baseAverageWarning = "Cannot start averaging: recording is not active.")
                null
            } else {
                coordinateAveragingController.start(System.currentTimeMillis()).also(::updateCoordinateAverageState)
            }
        }
        if (result == null) {
            serviceDiagnostic(DiagnosticCode.AVERAGE_RECORDING_REQUIRED, DiagnosticSeverity.WARNING,
                DiagnosticCause.UNAVAILABLE, DiagnosticLevel.VERBOSE)
        } else reportAverageRejection(result)
        broadcastState()
    }

    private fun reportAverageRejection(result: CoordinateAverageAddResult?) {
        if (result == null || result.accepted) return
        val code = if (result.fixClassChanged) DiagnosticCode.AVERAGE_FIX_CHANGED else DiagnosticCode.AVERAGE_FIX_UNAVAILABLE
        val cause = if (result.fixClassChanged) DiagnosticCause.INCOMPATIBLE else DiagnosticCause.UNAVAILABLE
        serviceDiagnostic(code, DiagnosticSeverity.WARNING, cause, DiagnosticLevel.VERBOSE)
    }

    private fun stopCoordinateAveraging() {
        synchronized(coordinateAveragingController) {
            coordinateAveragingController.stop("Stopped")
            updateCoordinateAverageState(null)
        }
        broadcastState()
    }

    private fun updateCoordinateAverageState(result: CoordinateAverageAddResult?) {
        val summary = coordinateAveragingController.summary()
        val warning = when {
            result != null && !result.accepted -> result.reason
            coordinateAveragingController.lastStopReason != null -> coordinateAveragingController.lastStopReason
            else -> null
        }
        state = state.copy(
            baseAverageSummary = summary?.toDisplayText(),
            baseAverageWarning = warning,
            baseAverageActive = coordinateAveragingController.active,
            baseAverageLatDeg = summary?.latMeanDeg,
            baseAverageLonDeg = summary?.lonMeanDeg,
            baseAverageHeightM = summary?.heightMeanM,
            baseAverageMslAltitudeM = summary?.mslAltitudeMeanM,
            baseAverageSampleCount = summary?.sampleCount ?: 0,
        )
    }

    private fun CoordinateAverageSummary.toDisplayText(): String =
        "Avg ${latMeanDeg.formatFixed(9)}, ${lonMeanDeg.formatFixed(9)}, " +
            "h=${heightMeanM.formatFixed(3)} m, " +
            "alt=${mslAltitudeMeanM?.formatFixed(3) ?: "n/a"} m, n=$sampleCount"

    private fun Double.formatFixed(decimals: Int): String =
        "%.${decimals}f".format(java.util.Locale.US, this)

    private fun compileReceiverCommands(
        phase: CompilePhase,
        receiverFamily: String,
        script: String,
    ): List<org.rtkcollector.receiver.api.ReceiverCommand> {
        return try {
            if (receiverFamily.startsWith("ublox", ignoreCase = true)) {
                org.rtkcollector.receiver.ublox.UbloxScriptCompiler.compile(script)
            } else {
                script.lineSequence()
                    .map(String::trim)
                    .filter { it.isNotBlank() }
                    .map {
                        org.rtkcollector.receiver.api.ReceiverCommand(
                            label = it.take(40),
                            payload = "$it\r\n".toByteArray(Charsets.US_ASCII),
                        )
                    }
                    .toList()
            }
        } catch (error: Exception) {
            val severity = when (phase) {
                CompilePhase.START -> RecordingErrorSeverity.FATAL
                CompilePhase.STOP -> RecordingErrorSeverity.DEGRADED
            }
            state = state.copy(
                lastError = error.message ?: error.javaClass.simpleName,
                errorCategory = RecordingErrorCategory.RECEIVER_COMMAND,
                errorSeverity = severity,
            ).preservingFatalError(state)
            broadcastState()
            if (phase == CompilePhase.START) {
                throw error
            }
            emptyList()
        }
    }

    private data class ReceiverAdvisories(
        val raw: AdvisoryFanout,
        val checked: (ReceiverAdvisoryRead, CheckedReceiverRead) -> Unit,
    )

    private fun buildAdvisoryFanout(
        recorder: SessionRawRecorder,
        solutions: LiveSolutionWriters,
        diagnostics: SessionDiagnostics,
        eventSink: CaptureEventSink,
        exportNmea: Boolean,
        nmeaExportOptions: Um980NmeaExportOptions,
        exportJsonSolution: Boolean,
        mockRead: MockAdvisoryRead,
        savesObservations: Boolean,
    ): ReceiverAdvisories {
        val ggaParser = NmeaGgaParser()
        val gsaParser = NmeaGsaParser()
        val gstParser = NmeaGstParser()
        val gsvParser = NmeaGsvParser()
        val nmeaExporter = NmeaSentenceExtractor()
        val solutionParser = Um980AsciiSolutionParser()
        val obsvmaParser = Um980ObsvmaParser()
        val framedMockRead = mockRead.forCheckedFrames()
        var framedOwner: ReceiverAdvisoryRead? = null
        var framedGap = 0L
        val replyFraming = Um980SaveReplyFraming()
        val frequencyTracker = Um980MessageFrequencyTracker()
        val ubloxFrequencyTracker = UbloxMessageFrequencyTracker()
        var rtcmExtractor = Rtcm3Extractor(validateCrc = true)
        val uploadRawRange = if (savesObservations && casterUploadController != null) ReceiverRawFrameRange() else null
        val rtklibConsumer = AdvisoryConsumer("rtklib-rover-input") { bytes ->
        if (!running.get() || activeRecorder !== recorder) return@AdvisoryConsumer
        if (mockRead.context.origin !is ReceiverAdvisoryRead) return@AdvisoryConsumer
        val admission = mockRead.context.admission
        val ingress = recorder.correctionIngress
        if (ingress != null) {
            if (admission?.correctionGeneration != null && correctionSolverStart != null) {
                val sample = RtklibInputChunk(RtklibInputStreamKind.ROVER, bytes, System.currentTimeMillis(),
                    admission.rxEnd, mockRead.generation, mockRead.context.gapBefore)
                ingress.offerRover(admission, sample) { owner, pending -> dispatchCorrectionRover(recorder, owner, pending) }
            }
            return@AdvisoryConsumer
        }
        receivingRtklib()?.offerRoverBytes(
            bytes = bytes,
            timestampMillis = System.currentTimeMillis(),
            sessionOffsetBytes = admission?.rxEnd,
            mockGeneration = mockRead.generation,
            mockGapBefore = mockRead.context.gapBefore,
        )
        }
        val acceptUnicore: (CheckedReceiverFrame, RxAdmission) -> Unit = unicore@{ checked, read ->
        val record = checked.record
        val mockRead = framedMockRead
        val telemetry = record.kind == "unicore_ascii" || record.kind == "unicore_binary" ||
            record.kind == "nmea" && record.text?.startsWith("\$command,", ignoreCase = true) != true
        if (replyFraming.accept(org.rtkcollector.receiver.unicore.Um980StreamRecord(
                record.kind, record.bytes, record.text, record.startInInput,
            ), telemetry)) {
            receiverReply.get()?.observeFrame(read.usbGeneration, checked.start, record.bytes)
        }
        if (!telemetry) return@unicore
        when (record.kind) {
            "nmea" -> {
                if (exportNmea) {
                    nmeaExporter.accept(record.bytes).forEach { sentence ->
                        solutions.offer(SessionArtifactFile.RECEIVER_SOLUTION_NMEA, sentence)
                    }
                }
                ggaParser.accept(record.bytes).forEach { fix ->
                    frequencyTracker.record(Um980MessageKind.GGA, System.currentTimeMillis())
                    if (exportJsonSolution) {
                        solutions.offer(SessionArtifactFile.RECEIVER_SOLUTION_JSONL, fix.toJson())
                    }
                    state = state.copy(
                        ggaFixQuality = fix.fixQuality,
                        hdopVdop = dopPairDisplay(fix.hdop, state.vdop),
                        differentialAge = fix.differentialAgeS?.let { "%.1f s".format(java.util.Locale.US, it) }
                            ?: state.differentialAge,
                    )
                    val now = System.currentTimeMillis()
                    if (ReceiverNavigationLayout.completeNmea(record.bytes, record.text)) {
                        applyPrimaryScreenCandidate(fix.toCandidate("um980", now), now, "NMEA-GGA", mockRead)
                    }
                }
                gsaParser.accept(record.bytes).forEach { dop ->
                    markSatelliteTelemetryObserved()
                    val now = System.currentTimeMillis()
                    offerSatelliteMonitorObservations(
                        engines = listOf(SatelliteMonitorEngine.IN_DEVICE_RTK),
                        source = SatelliteMonitorSource.SOLUTION,
                        receivedAtEpochMillis = now,
                        observations = NmeaSatelliteMonitorMapper.solutionUsageObservations(
                            dop = dop,
                            observedAtEpochMillis = now,
                        ),
                    )
                    state = state.copy(
                        pdop = dop.pdop?.let { "%.1f".format(java.util.Locale.US, it) } ?: state.pdop,
                        vdop = dop.vdop ?: state.vdop,
                        hdopVdop = dopPairDisplay(dop.hdop, dop.vdop ?: state.vdop),
                    )
                }
                gstParser.accept(record.bytes).forEach { error ->
                    state = state.copy(
                        latError = error.latErrorM?.let(::metersDisplay) ?: state.latError,
                        lonError = error.lonErrorM?.let(::metersDisplay) ?: state.lonError,
                    )
                }
                gsvParser.accept(record.bytes).forEach { view ->
                    markSatelliteTelemetryObserved()
                    val now = System.currentTimeMillis()
                    offerSatelliteMonitorObservations(
                        engines = receiverObservationMonitorEngines(),
                        source = SatelliteMonitorSource.ROVER,
                        receivedAtEpochMillis = now,
                        observations = NmeaSatelliteMonitorMapper.visibleObservations(
                            view = view,
                            observedAtEpochMillis = now,
                        ),
                    )
                }
            }
            "unicore_ascii" -> {
                obsvmaParser.accept(record.bytes).forEach { epoch ->
                    markSatelliteTelemetryObserved()
                    offerSatelliteMonitorObservations(
                        engines = receiverObservationMonitorEngines(),
                        source = SatelliteMonitorSource.ROVER,
                        receivedAtEpochMillis = System.currentTimeMillis(),
                        observations = epoch.observations,
                    )
                }
                solutionParser.accept(record.bytes).forEach { solution ->
                    when (solution.logName) {
                        "PPPNAVA" -> {
                            frequencyTracker.record(Um980MessageKind.PPPNAV, System.currentTimeMillis())
                            if (exportJsonSolution) {
                                solutions.offer(SessionArtifactFile.RECEIVER_PPP_SOLUTION_JSONL, solution.toJson())
                            }
                            state = state.copy(
                                pppStatus = um980PppStatusLabel(
                                    solutionStatus = solution.solutionStatus,
                                    positionType = solution.positionType,
                                ) ?: state.pppStatus,
                            )
                        }
                        "ADRNAVA" -> {
                            frequencyTracker.record(Um980MessageKind.ADRNAV, System.currentTimeMillis())
                            if (exportJsonSolution) {
                                solutions.offer(SessionArtifactFile.RECEIVER_SOLUTION_JSONL, solution.toJson())
                            }
                            state = state.withReceiverRtkAsciiSolution(solution)
                        }
                        "BESTNAVA" -> {
                            frequencyTracker.record(Um980MessageKind.BESTNAV, System.currentTimeMillis())
                            if (exportJsonSolution) {
                                solutions.offer(SessionArtifactFile.RECEIVER_SOLUTION_JSONL, solution.toJson())
                            }
                            if (ReceiverNavigationLayout.completeBestnavAscii(record.bytes, record.text)) {
                                val now = System.currentTimeMillis()
                                applyPrimaryScreenCandidate(
                                    solution.toBestnavCandidate(now), now, "UM980-BESTNAV", mockRead,
                                ) {
                                    state = state.copy(bestnavPositionType = solution.positionType)
                                        .withReceiverRtkAsciiSolution(solution)
                                }
                            }
                        }
                    }
                }
            }
            "unicore_binary" -> {
                when (Um980BinaryParser.messageId(record.bytes)) {
                    12, 138 -> {
                        recordCorrectionRoverClock(mockRead, MockDeviceTime.unicoreBinary(record.bytes))
                        recordAlarmRoverReceipt(mockRead, record.bytes)
                        mockRead.recordRover(record.bytes, activeReceiverFamily, ::receivingRtklib)
                    }
                }
                recordBinaryFrequency(record.bytes, frequencyTracker)
                val now = System.currentTimeMillis()
                offerSatelliteMonitorObservations(
                    engines = receiverObservationMonitorEngines(),
                    source = SatelliteMonitorSource.ROVER,
                    receivedAtEpochMillis = now,
                    observations = Um980BinaryParser.parseObsvmbObservations(record.bytes) +
                        Um980BinaryParser.parseObsvmcmpbObservations(record.bytes),
                )
                offerSatelliteMonitorObservations(
                    engines = listOf(SatelliteMonitorEngine.IN_DEVICE_RTK),
                    source = SatelliteMonitorSource.SOLUTION,
                    receivedAtEpochMillis = now,
                    observations = Um980BinaryParser.parseBestsatbObservations(record.bytes),
                )
                Um980BinaryParser.parseBestnavb(record.bytes)?.let { telemetry ->
                    val deviceTime = MockDeviceTime.unicoreBinary(record.bytes)
                    recordCorrectionRoverClock(mockRead, deviceTime)
                    markSatelliteTelemetryObserved()
                    if (exportJsonSolution) {
                        solutions.offer(SessionArtifactFile.RECEIVER_SOLUTION_JSONL, telemetry.toJson())
                    }
                    if (exportNmea) {
                        Um980NmeaExporter.export(telemetry, nmeaExportOptions).forEach { sentence ->
                            solutions.offer(SessionArtifactFile.RECEIVER_SOLUTION_NMEA, sentence)
                        }
                    }
                    if (ReceiverNavigationLayout.completeBestnavBinary(record.bytes)) {
                        val now = deviceSolutionWallClock()
                        applyPrimaryScreenCandidate(
                            telemetry.toBestnavCandidate(now), now, "UM980-BESTNAV", mockRead,
                            mockTime = { deviceTime },
                        ) { state = state.withUm980Telemetry(telemetry).withReceiverRtkTelemetry(telemetry) }
                    }
                }
                Um980BinaryParser.parseAdrnavb(record.bytes)?.let { telemetry ->
                    markSatelliteTelemetryObserved()
                    if (exportJsonSolution) {
                        solutions.offer(SessionArtifactFile.RECEIVER_SOLUTION_JSONL, telemetry.toJson())
                    }
                    state = state.withUm980Telemetry(telemetry)
                        .withReceiverRtkTelemetry(telemetry)
                }
                Um980BinaryParser.parsePppnavb(record.bytes)?.let { telemetry ->
                    markSatelliteTelemetryObserved()
                    if (exportJsonSolution) {
                        solutions.offer(SessionArtifactFile.RECEIVER_PPP_SOLUTION_JSONL, telemetry.toJson())
                    }
                    state = state.copy(
                        pppStatus = telemetry.pppStatusLabel() ?: state.pppStatus,
                    )
                    val now = System.currentTimeMillis()
                    val receipt = mockRead.receiverFrameReceivedMillis
                    val age = receipt?.let { SystemClock.elapsedRealtime() - it }
                    val fresh = receipt != null && age != null && age in 0L..5_000L
                    telemetry.toPppCandidate(now)?.let {
                        if (publishReceiverHealth(mockRead.context.origin) {
                            if (fresh && receipt != null) {
                                solutionCandidates[it.sourceId] = it
                                receiverSolutionReceipts[it.sourceId] = it to receipt
                            }
                        }) {
                            mockRead.offer(it, { MockDeviceTime.unicoreBinary(record.bytes) }, fresh = fresh)
                        }
                    }
                }
                Um980BinaryParser.parseRtkstatusb(record.bytes)?.let { telemetry ->
                    markSatelliteTelemetryObserved()
                    if (exportJsonSolution) {
                        solutions.offer(SessionArtifactFile.QUALITY_LIVE_JSONL, telemetry.toJson())
                    }
                    state = state.withReceiverRtkTelemetry(telemetry)
                }
                Um980BinaryParser.parseRtcmstatusb(record.bytes)?.let { telemetry ->
                    markSatelliteTelemetryObserved()
                    if (exportJsonSolution) {
                        solutions.offer(SessionArtifactFile.QUALITY_LIVE_JSONL, telemetry.toJson())
                    }
                    state = state.withRtcmDecodedTelemetry(telemetry)
                }
                Um980BinaryParser.parseStadopb(record.bytes)?.let { telemetry ->
                    markSatelliteTelemetryObserved()
                    if (exportJsonSolution) {
                        solutions.offer(SessionArtifactFile.QUALITY_LIVE_JSONL, telemetry.toJson())
                    }
                    state = state.withUm980Telemetry(telemetry)
                }
            }
        }
        val displayNow = System.currentTimeMillis()
        val receiverNow = Um980BinaryParser.receiverTimestampMillis(record.bytes)
        state = state.copy(
            um980Frequency = frequencyTracker.display(displayNow, receiverNow),
        )
        }
        val rtcmConsumer = AdvisoryConsumer("rtcm3-extractor") { bytes ->
        val origin = mockRead.context.origin
        val uploader = casterUploadController
        fun ownsUpload() = uploader != null && uploader === casterUploadController && running.get() &&
            origin != null && origin === receiverRead && !usbRecoveryNeeded.get() &&
            startupUploadAdmitted && state.lifecycle == RecordingLifecycleState.RECORDING
        val frames = rtcmExtractor.accept(bytes)
        uploadRawRange?.observe(mockRead.context)
        frames.forEach { frame ->
            val baseUploadQueued = routeBaseCasterUploadFrame(
                frame = frame,
                uploaderActive = ownsUpload() && mockRead.frameStartedOnPromotedReceiver(frame.startInInput),
                appendDroppedEvent = { invalid ->
                    diagnostics.record("base-caster-upload-frame-dropped", "Invalid RTCM frame withheld.",
                        critical = true,
                        fields = mapOf("reason" to "invalid-rtcm-crc", "messageType" to invalid.messageType,
                            "frameBytes" to invalid.bytes.size,
                            "rxOffsetBytes" to uploadRawRange?.offset(invalid.startInInput, invalid.bytes.size)))
                },
                enqueueAuditedUpload = { frameBytes, messageType ->
                    solutions.offerBytes(SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3, frameBytes) { audited ->
                        val receiptTime = SystemClock.elapsedRealtimeNanos()
                        if (ownsUpload() && uploader?.offer(audited, messageType, receiptTime) == true) {
                            boundUploadAlarm?.takeIf { it.controller === uploader }?.let {
                                postUploadAlarm(it) { it.evidence.frameAdmitted(receiptTime) }
                            }
                        }
                    }.also { queued ->
                        if (!queued) diagnostics.record("base-caster-upload-audit-overflow",
                            "RTCM frame withheld because its upload audit could not accept it.", "DEGRADED")
                    }
                },
            )
            if (frame.crcValid != true) return@forEach
            if (savesObservations) solutions.offerBytes(SessionArtifactFile.RTCM_EXTRACTED_RTCM3, frame.bytes)
            solutions.offer(SessionArtifactFile.QUALITY_LIVE_JSONL,
                """{"type":"rtcm3-frame","payloadLength":${frame.payloadLength},"messageType":${frame.messageType ?: "null"},"crcValid":${frame.crcValid ?: "null"},"baseCasterUploadAuditQueued":${baseUploadQueued ?: "null"}}""",
            )
            recordSatelliteMonitorRtcmMsm(frame)
            val referenceStation = Rtcm3ReferenceStationParser.parse(frame)
            recorder.countRtcmFrames(1)
            if (referenceStation != null) state = state.withRtcmReferenceStation(referenceStation)
        }
        }
        return ReceiverAdvisories(
            raw = AdvisoryFanout(eventSink, listOf(rtklibConsumer, rtcmConsumer)) {
                rtcmExtractor = Rtcm3Extractor(validateCrc = true)
            },
            checked = { owner, read ->
                if (framedOwner !== owner || framedGap != read.gap) {
                    if (read.gap != 0L) {
                        replyFraming.loseContinuity()
                        receiverReply.get()?.framingLost()
                    }
                    framedOwner = owner
                    framedGap = read.gap
                    sharedNmeaGgaParser = NmeaGgaParser()
                }
                for (frame in read.frames) {
                    if (owner !== receiverRead || !running.get() || usbRecoveryNeeded.get() || activeRecorder !== recorder) break
                    if (!owner.ownsLiveFrame(frame)) continue
                    framedMockRead.beginCheckedFrame(read, frame, owner)
                    if (activeReceiverFamily.startsWith("ublox", ignoreCase = true)) {
                        parseUbloxAdvisory(frame.record, deviceSolutionWallClock(), solutions, exportNmea,
                            exportJsonSolution, framedMockRead, ubloxFrequencyTracker, requireValidPositionForExport = !savesObservations)
                    } else {
                        acceptUnicore(frame, read.admission)
                    }
                }
            },
        )
    }

    private fun UbloxTelemetry.toJson(): String =
        """{"type":"ublox-nav-pvt","source":"${source.jsonEscape()}","utcTime":${utcTime.jsonStringOrNull()},"fixClass":${fixClass?.name.jsonStringOrNull()},"latDeg":${latDeg ?: "null"},"lonDeg":${lonDeg ?: "null"},"ellipsoidalHeightM":${ellipsoidalHeightM ?: "null"},"altitudeM":${mslAltitudeM ?: "null"},"horizontalAccuracyM":${horizontalAccuracyM ?: "null"},"verticalAccuracyM":${verticalAccuracyM ?: "null"},"satellitesUsed":${satellitesUsed ?: "null"},"rawObservationsPresent":$rawObservationsPresent}"""

    private fun RecordingServiceState.withUm980Telemetry(telemetry: Um980Telemetry): RecordingServiceState =
        copy(
            bestnavPositionType = telemetry.positionType?.takeIf { telemetry.source == "BESTNAVB" } ?: bestnavPositionType,
            latError = telemetry.latErrorM?.let(::metersDisplay) ?: latError,
            lonError = telemetry.lonErrorM?.let(::metersDisplay) ?: lonError,
            pdop = telemetry.pdop?.let { "%.1f".format(java.util.Locale.US, it) } ?: pdop,
            vdop = telemetry.vdop ?: vdop,
            hdopVdop = dopPairDisplay(telemetry.hdop, telemetry.vdop).takeUnless { it == "n/a" } ?: hdopVdop,
            differentialAge = telemetry.differentialAgeS?.let { "%.1f s".format(java.util.Locale.US, it) } ?: differentialAge,
            baseline = telemetry.baselineLengthM?.let(::distanceDisplay)
                ?: baselineDisplay(telemetry.latDeg ?: latDeg, telemetry.lonDeg ?: lonDeg, ntripBaseLatDeg, ntripBaseLonDeg)
                ?: baseline,
        )

    private fun RecordingServiceState.withReceiverRtkAsciiSolution(solution: Um980AsciiSolution): RecordingServiceState {
        val nowMillis = android.os.SystemClock.elapsedRealtime()
        val status = classifyReceiverRtkStatus(
            positionType = solution.positionType,
            solutionStatus = solution.solutionStatus,
            calculateStatus = rtkCalculateStatus,
            differentialAgeS = null,
            recentCorrectionInput = hasRecentCorrectionInput(),
            recentReceiverRtcmDecoded = hasRecentRtcmDecoded(),
        )
        return copy(
            receiverRtkStatus = status,
            rtkPositionType = solution.positionType ?: rtkPositionType,
            receiverRtkEvidenceAtMillis = nowMillis,
        )
    }

    private fun RecordingServiceState.withReceiverRtkTelemetry(telemetry: Um980Telemetry): RecordingServiceState {
        val nowMillis = android.os.SystemClock.elapsedRealtime()
        val positionType = telemetry.rtkPositionType ?: telemetry.positionType
        val calculateStatus = telemetry.rtkCalculateStatus ?: rtkCalculateStatus
        val status = classifyReceiverRtkStatus(
            positionType = positionType,
            solutionStatus = telemetry.solutionStatus,
            calculateStatus = calculateStatus,
            differentialAgeS = telemetry.differentialAgeS,
            recentCorrectionInput = hasRecentCorrectionInput(),
            recentReceiverRtcmDecoded = hasRecentRtcmDecoded(),
        )
        return copy(
            receiverRtkStatus = status,
            rtkPositionType = positionType ?: rtkPositionType,
            rtkCalculateStatus = calculateStatus,
            rtkCalculateStatusDescription = telemetry.rtkCalculateStatusDescription ?: rtkCalculateStatusDescription,
            receiverRtkEvidenceAtMillis = nowMillis,
        )
    }

    private fun RecordingServiceState.withRtcmDecodedTelemetry(telemetry: Um980Telemetry): RecordingServiceState {
        val nowElapsedMillis = android.os.SystemClock.elapsedRealtime()
        return copy(
            rtcmDecodedAtMillis = nowElapsedMillis,
            rtcmLastMessageId = telemetry.rtcmMessageId ?: rtcmLastMessageId,
            rtcmLastBaseId = telemetry.rtcmBaseId ?: rtcmLastBaseId,
            correctionLastUpdatedAtMillis = System.currentTimeMillis(),
            receiverRtkStatus = receiverRtkStatusAfterRtcmDecoded(
                previousStatus = receiverRtkStatus,
                lastReceiverRtkEvidenceAtMillis = receiverRtkEvidenceAtMillis,
                nowMillis = nowElapsedMillis,
            ),
        )
    }

    private fun RecordingServiceState.hasRecentRtcmDecoded(): Boolean =
        rtcmDecodedAtMillis?.let { android.os.SystemClock.elapsedRealtime() - it < RTCM_STATUS_RECENT_MILLIS } == true

    private fun RecordingServiceState.hasRecentCorrectionInput(): Boolean =
        correctionInputRtcmAtMillis?.let { android.os.SystemClock.elapsedRealtime() - it < RTCM_STATUS_RECENT_MILLIS } == true

    private fun RecordingServiceState.withRtcmReferenceStation(station: Rtcm3ReferenceStation): RecordingServiceState {
        val baseLat = station.latDeg
        val baseLon = station.lonDeg
        return copy(
            ntripStationId = station.stationId.toString(),
            ntripBaseLatDeg = baseLat,
            ntripBaseLonDeg = baseLon,
            ntripBaseLatLon = latLonDisplay(baseLat, baseLon),
            baseline = baselineDisplay(latDeg, lonDeg, baseLat, baseLon) ?: baseline,
        )
    }

    private fun RecordingServiceState.withCasterUploadSnapshot(
        snapshot: NtripCasterUploadSnapshot,
        recordingGeneration: Long,
    ): RecordingServiceState {
        val uploadHasProblem = !snapshot.lastError.isNullOrBlank() &&
            snapshot.state != "STOPPED" &&
            errorSeverity != RecordingErrorSeverity.FATAL
        return copy(
            baseCasterUploadState = snapshot.state,
            baseCasterUploadUrl = snapshot.mountpointUrl.ifBlank { baseCasterUploadUrl },
            baseCasterUploadBytes = snapshot.bytesUploaded,
            baseCasterUploadDroppedBytes = snapshot.bytesDropped,
            baseCasterUploadLastError = snapshot.lastError,
            baseCasterUploadBitrateKbps = snapshot.bitrateKbps,
            baseCasterUploadRtcmHz = snapshot.totalRtcmHz,
            baseCasterUploadMessageRates = snapshot.messageRates.joinToString(",") { rate ->
                "${rate.messageType}=${"%.2f".format(java.util.Locale.US, rate.hz)}"
            },
            baseCasterUploadRetryDelaySeconds = snapshot.currentRetryDelayMillis
                ?.let { (it / 1_000L).toInt() }
                ?: 0,
            baseCasterUploadConsecutiveFailures = snapshot.consecutiveFailures,
            baseCasterUploadSafetyEnabled = snapshot.safetyEnabled,
            baseCasterUploadSafetyForced = snapshot.safetyForced,
            baseCasterUploadStopReason = snapshot.stopReason,
            lastError = if (uploadHasProblem) snapshot.lastError else lastError,
            errorCategory = if (uploadHasProblem) RecordingErrorCategory.NTRIP else errorCategory,
            errorSeverity = if (uploadHasProblem) RecordingErrorSeverity.DEGRADED else errorSeverity,
            errorTransferDirection = if (uploadHasProblem) TransferDirection.UPLOAD else errorTransferDirection,
            errorTransferIncident = if (!uploadHasProblem) errorTransferIncident else
                snapshot.failureAttempt?.takeIf { it > 0 && recordingGeneration >= 0 }?.let {
                    TransferIncident(recordingGeneration, TransferDirection.UPLOAD, it)
                },
            correctionStallError = if (uploadHasProblem) false else correctionStallError,
        ).preservingFatalError(this)
    }

    private fun sessionModeFrom(receiverRole: String?): SessionMode =
        when (receiverRole) {
            "FIXED_BASE" -> SessionMode.FIXED_BASE
            "BASE_CALIBRATION" -> SessionMode.TEMPORARY_BASE_PREPARATION
            "REPLAY_TEST" -> SessionMode.REPLAY_TEST
            else -> SessionMode.ROVER
        }

    private fun Intent.usbDevice(): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(EXTRA_USB_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(EXTRA_USB_DEVICE)
        }

    private fun Intent.optionalDoubleExtra(name: String): Double? =
        if (hasExtra(name)) getDoubleExtra(name, Double.NaN).takeUnless { it.isNaN() } else null

    internal fun rtcmFrameCount(): Long = activeRecorder?.rtcmFrames ?: state.rtcmFrames

    internal class SessionRawRecorder(
        private val writers: RecordingSessionWriters,
        val savesObservations: Boolean,
        private val recordCorrectionInput: Boolean,
        initialFlushElapsedRealtimeMillis: Long,
        private val rawFlushPolicy: RawRecordingFlushPolicy = RawRecordingFlushPolicy(),
        private val offerCorrectionMirror: (ByteArray) -> Unit = {},
    ) : RawRecorder {
        private val correctionSourceRefs = mutableMapOf<Pair<org.rtkcollector.app.profile.CasterRevision, String>, String>()

        fun sourceReference(owner: org.rtkcollector.app.profile.CasterRevision, mountpoint: String): String =
            synchronized(correctionSourceRefs) {
                correctionSourceRefs.getOrPut(owner to mountpoint) { java.util.UUID.randomUUID().toString() }
            }
        fun stationBandOwner(sourceRef: String): StationBandOwner? = synchronized(correctionSourceRefs) {
            correctionSourceRefs.entries.firstOrNull { it.value == sourceRef }?.key?.let { (owner, mountpoint) ->
                runCatching { StationBandOwner(owner, mountpoint) }.getOrNull()
            }
        }
        val admission = RoverAdmission()
        // Extraction and correction intake share this counter, not a copied dashboard value.
        private val receivedRtcm = java.util.concurrent.atomic.AtomicLong()
        val rtcmFrames: Long get() = receivedRtcm.get()
        fun countRtcmFrames(count: Int) { receivedRtcm.addAndGet(count.toLong()) }
        @Volatile var correctionIngress: IndexedCorrectionIngress? = null
            private set
        private var unflushedReceiverRxBytes: Long = 0
        private var lastRawFlushElapsedRealtimeMillis: Long = initialFlushElapsedRealtimeMillis
        var receiverRxBytes: Long = 0
            private set
        private val savedTxBytes = java.util.concurrent.atomic.AtomicLong()
        val txToReceiverBytes: Long get() = savedTxBytes.get()
        var correctionInputBytes: Long = 0
            private set
        @Volatile var correctionBytesReceived: Long = 0
            private set
        private val savedNmeaBytes = java.util.concurrent.atomic.AtomicLong()
        val nmeaBytes: Long get() = savedNmeaBytes.get()

        override fun appendReceiverBytes(bytes: ByteArray) {
            try {
                writers.appendReceiverRx(bytes)
            } catch (error: Throwable) {
                throw RawRecordingStorageException("Unable to write receiver-rx.raw.", error,
                    artifact = "receiver-rx.raw", operation = "append")
            }
            receiverRxBytes += bytes.size
            unflushedReceiverRxBytes += bytes.size
        }

        override fun appendTransmittedBytes(bytes: ByteArray) {
            writers.appendTxToReceiver(bytes)
            savedTxBytes.addAndGet(bytes.size.toLong())
        }

        fun appendReconnectedTx(generation: Long, bytes: ByteArray) {
            writers.appendReconnectedTx(generation, bytes)
            savedTxBytes.addAndGet(bytes.size.toLong())
        }

        override fun appendCorrectionInputBytes(bytes: ByteArray) {
            correctionBytesReceived += bytes.size
            if (recordCorrectionInput) {
                writers.appendCorrectionInput(bytes)
                correctionInputBytes += bytes.size
                offerCorrectionMirror(bytes)
            }
        }

        fun enableCorrectionIngress(diagnostics: SessionDiagnostics? = null) {
            check(correctionIngress == null)
            correctionIngress = IndexedCorrectionIngress(admission, recordCorrectionInput, { bytes ->
                writers.appendCorrectionInput(bytes)
                correctionInputBytes += bytes.size
                offerCorrectionMirror(bytes)
            }, writers::appendCorrectionBoundary, observeCorrection = { correctionBytesReceived += it },
                observeOmittedTransition = { transition ->
                    diagnostics?.record("correction-dial", "Correction inputs not retained.", critical = true,
                        fields = mapOf("generation" to transition.generation, "phase" to transition.phase,
                            "ownerId" to transition.sourceRef, "rxEnd" to transition.cursor.rxEnd,
                            "correctionEnd" to transition.cursor.correctionEnd))
                })
        }

        fun finishCorrectionIntegrity(): CorrectionInputIntegrity? {
            val ingress = correctionIngress ?: return null
            val fingerprint = writers.retainedRoverFingerprint().takeIf {
                it.lengthBytes == receiverRxBytes && it.lengthBytes == admission.observedEnd()
            } ?: return null
            return ingress.finish(fingerprint)
        }

        override fun close() {
            writers.flushRaw()
        }

        fun flushRawIfDue(nowElapsedRealtimeMillis: Long) {
            val elapsed = (nowElapsedRealtimeMillis - lastRawFlushElapsedRealtimeMillis).coerceAtLeast(0L)
            if (!rawFlushPolicy.isFlushDue(unflushedReceiverRxBytes, elapsed)) return
            flushRawNow(nowElapsedRealtimeMillis)
        }

        fun flushRawNow(nowElapsedRealtimeMillis: Long) {
            if (unflushedReceiverRxBytes == 0L) return
            try {
                writers.flushRaw()
            } catch (error: Throwable) {
                throw RawRecordingStorageException("Unable to flush receiver-rx.raw.", error,
                    artifact = "receiver-rx.raw", operation = "flush")
            }
            unflushedReceiverRxBytes = 0
            lastRawFlushElapsedRealtimeMillis = nowElapsedRealtimeMillis
        }

        fun recordNmeaBytes(bytes: Int) {
            savedNmeaBytes.addAndGet(bytes.toLong())
        }
    }

    private class SessionEventSink(private val diagnostics: SessionDiagnostics) : CaptureEventSink {
        override fun recordEvent(event: CaptureEvent) {
            val fields = event.failure?.let { failureDiagnosticAttributes(it,
                artifact = if (event.type == "recorder-close-error") "receiver-rx.raw" else null,
                operation = if (event.type == "recorder-close-error") "flush" else "close") }.orEmpty()
            val isFailure = event.failure != null || event.type.endsWith("-error")
            diagnostics.record(event.type, if (isFailure) "Capture operation failed." else event.message,
                if (isFailure) "ERROR" else "INFO",
                critical = event.failure != null, fields = fields)
        }
    }

    companion object {
        private val alarmEnvironmentProbe = java.util.concurrent.ThreadPoolExecutor(0, 1, 30,
            java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue<Runnable>(),
            java.util.concurrent.ThreadFactory { Thread(it, "rtkcollector-alarm-audibility").apply { isDaemon = true } },
            java.util.concurrent.ThreadPoolExecutor.DiscardPolicy())
        private const val ADVISORY_SHUTDOWN_WAIT_MILLIS = 1_000L
        private const val ADVISORY_SHUTDOWN_RETRY_MILLIS = 1_000L
        private const val CAPTURE_SHUTDOWN_WAIT_MILLIS = 1_500L
        private const val CAPTURE_SHUTDOWN_RETRY_MILLIS = 1_000L
        private const val CASTER_UPLOAD_SHUTDOWN_WAIT_MILLIS = 1_000L
        private const val CASTER_UPLOAD_SHUTDOWN_RETRY_MILLIS = 1_000L
        private const val NTRIP_SHUTDOWN_WAIT_MILLIS = 1_000L
        private const val NTRIP_SWITCH_MAX_CORRECTION_AGE_MILLIS = 15_000L
        private const val NTRIP_SHUTDOWN_RETRY_MILLIS = 1_000L
        private const val NTRIP_REPLACEMENT_WAIT_MILLIS = 1_000L
        private const val NTRIP_REPLACEMENT_RETRY_MILLIS = 500L
        private const val NTRIP_RECONNECT_SHUTDOWN_WAIT_MILLIS = 1_500L
        private const val NTRIP_RECONNECT_SHUTDOWN_RETRY_MILLIS = 1_000L
        private const val PERSISTENT_WRITE_SHUTDOWN_WAIT_MILLIS = 1_000L
        private const val PERSISTENT_WRITE_SHUTDOWN_RETRY_MILLIS = 1_000L
        private const val RTKLIB_SHUTDOWN_WAIT_MILLIS = 1_000L
        private const val RTKLIB_SHUTDOWN_RETRY_MILLIS = 1_000L
        const val ACTION_START = "org.rtkcollector.app.recording.START"
        const val ACTION_STOP = "org.rtkcollector.app.recording.STOP"
        private const val EXTRA_STOP_CONFIRMATION = "stopConfirmation"
        private const val EXTRA_STOP_OWNER = "stopOwner"
        private const val EXTRA_STOP_ORIGIN = "stopOrigin"
        const val ACTION_ALARM_STATE = "org.rtkcollector.app.recording.ALARM_STATE"
        const val EXTRA_STATE_ALARM_TERMINAL_PENDING = "alarmTerminalPending"
        const val EXTRA_STATE_ALARM_MESSAGE = "alarmMessage"
        const val EXTRA_STATE_ALARM_DELIVERY = "alarmDelivery"
        private val alarmGenerationSequence = java.util.concurrent.atomic.AtomicLong(SystemClock.elapsedRealtimeNanos().coerceAtLeast(1))
        const val ACTION_QUERY = "org.rtkcollector.app.recording.QUERY"
        const val ACTION_UPDATE_NTRIP = "org.rtkcollector.app.recording.UPDATE_NTRIP"
        const val ACTION_DISABLE_NTRIP = "org.rtkcollector.app.recording.DISABLE_NTRIP"
        const val ACTION_UPDATE_MOCK_LOCATION = "org.rtkcollector.app.recording.UPDATE_MOCK_LOCATION"
        const val ACTION_WRITE_PERSISTENT_RECEIVER_CONFIG =
            "org.rtkcollector.app.recording.WRITE_PERSISTENT_RECEIVER_CONFIG"
        const val ACTION_START_COORDINATE_AVERAGING =
            "org.rtkcollector.app.recording.START_COORDINATE_AVERAGING"
        const val ACTION_STOP_COORDINATE_AVERAGING =
            "org.rtkcollector.app.recording.STOP_COORDINATE_AVERAGING"
        const val ACTION_STATE = "org.rtkcollector.app.recording.STATE"
        private const val EXTRA_STATE_PUBLICATION_EPOCH = "dashboardPublicationEpoch"
        internal const val EXTRA_STATE_PUBLICATION_SEQUENCE = "dashboardPublicationSequence"
        private val dashboardPublicationEpoch = java.util.concurrent.atomic.AtomicLong()
        private val dashboardPublicationSequence = java.util.concurrent.atomic.AtomicLong()

        /** Revalidate after Android delivery: a patch or Stop can overtake a queued broadcast. */
        internal fun isCurrentDashboardPublication(intent: Intent, afterSequence: Long = 0): Boolean {
            val sequence = intent.getLongExtra(EXTRA_STATE_PUBLICATION_SEQUENCE, 0)
            val epoch = intent.getLongExtra(EXTRA_STATE_PUBLICATION_EPOCH, -1)
            if (sequence <= afterSequence || epoch != dashboardPublicationEpoch.get()) return false
            val sessionId = intent.getStringExtra(EXTRA_STATE_SETUP_SESSION_ID)
            val revision = intent.getLongExtra(EXTRA_STATE_SETUP_REVISION, -1)
            return RecordingSetupBridge.isCurrentDashboardSetup(sessionId, revision) &&
                epoch == dashboardPublicationEpoch.get()
        }

        const val EXTRA_USB_DEVICE = "usbDevice"
        const val EXTRA_SERIAL_BAUD = "serialBaud"
        const val EXTRA_PROFILE_BAUD = "profileBaud"
        const val EXTRA_INIT_COMMANDS = "initCommands"
        const val EXTRA_BAUD_SWITCH_COMMANDS = "baudSwitchCommands"
        const val EXTRA_MODE_COMMANDS = "modeCommands"
        const val EXTRA_SHUTDOWN_COMMANDS = "shutdownCommands"
        const val EXTRA_PERSISTENT_COMMANDS = "persistentCommands"
        const val EXTRA_PERSISTENT_WRITE_LABEL = "persistentWriteLabel"
        const val EXTRA_PERSISTENT_TARGET_BAUD = "persistentTargetBaud"
        const val EXTRA_NTRIP_ENABLED = "ntripEnabled"
        const val EXTRA_NTRIP_HOST = "ntripHost"
        const val EXTRA_NTRIP_PORT = "ntripPort"
        const val EXTRA_NTRIP_TRANSPORT_MODE = "ntripTransportMode"
        const val EXTRA_NTRIP_TLS_VERIFICATION = "ntripTlsVerification"
        const val EXTRA_NTRIP_UNSAFE_TLS_ACKNOWLEDGED = "ntripUnsafeTlsAcknowledged"
        const val EXTRA_NTRIP_MOUNTPOINT = "ntripMountpoint"
        const val EXTRA_NTRIP_PROTOCOL_POLICY = "ntripProtocolPolicy"
        const val EXTRA_NTRIP_USERNAME = "ntripUsername"
        const val EXTRA_NTRIP_PASSWORD = "ntripPassword"
        const val EXTRA_NTRIP_SECRET_REF = "ntripSecretRef"
        const val EXTRA_NTRIP_GGA = "ntripGga"
        const val EXTRA_NTRIP_SEND_TO_RECEIVER = "ntripSendToReceiver"
        const val EXTRA_NTRIP_STATION_ID = "ntripStationId"
        const val EXTRA_NTRIP_BASE_LAT = "ntripBaseLat"
        const val EXTRA_NTRIP_BASE_LON = "ntripBaseLon"
        const val EXTRA_WORKFLOW_ID = "workflowId"
        const val EXTRA_WORKFLOW_NAME = "workflowName"
        const val EXTRA_RECEIVER_ROLE = "receiverRole"
        const val EXTRA_RECEIVER_PROFILE_ID = "receiverProfileId"
        const val EXTRA_UM980_PROFILE_ID = "um980ProfileId"
        const val EXTRA_COMMAND_PROFILE_ID = "commandProfileId"
        const val EXTRA_COMMAND_RECEIVER_FAMILY = "commandReceiverFamily"
        const val EXTRA_COMMAND_SATELLITE_TELEMETRY = "commandSatelliteTelemetry"
        const val EXTRA_USB_BAUD_PROFILE_ID = "usbBaudProfileId"
        const val EXTRA_NTRIP_CASTER_PROFILE_ID = "ntripCasterProfileId"
        const val EXTRA_NTRIP_MOUNTPOINT_PROFILE_ID = "ntripMountpointProfileId"
        const val EXTRA_RECORDING_POLICY_ID = "recordingPolicyId"
        const val EXTRA_RTKLIB_PROFILE_ID = "rtklibProfileId"
        const val EXTRA_RTKLIB_ENABLED = "rtklibEnabled"
        const val EXTRA_RTKLIB_PRESET = "rtklibPreset"
        const val EXTRA_RTKLIB_SNAPSHOT_ID = "rtklibSnapshotId"
        const val EXTRA_RTKLIB_ROUTE_PLAN = "rtklibRoutePlan"
        const val EXTRA_RTKLIB_VALIDATION_SUMMARY = "rtklibValidationSummary"
        const val EXTRA_RTKLIB_OUTPUT_NMEA = "rtklibOutputNmea"
        const val EXTRA_RTKLIB_OUTPUT_POS = "rtklibOutputPos"
        const val EXTRA_RTKLIB_MAX_ROVER_QUEUE_BYTES = "rtklibMaxRoverQueueBytes"
        const val EXTRA_RTKLIB_MAX_CORRECTION_QUEUE_BYTES = "rtklibMaxCorrectionQueueBytes"
        const val EXTRA_RTKLIB_FREQUENCY_COUNT = "rtklibFrequencyCount"
        const val EXTRA_RTKLIB_SERVER_CYCLE_MILLIS = "rtklibServerCycleMillis"
        const val EXTRA_RTKLIB_SERVER_BUFFER_BYTES = "rtklibServerBufferBytes"
        const val EXTRA_RTKLIB_SOLUTION_BUFFER_BYTES = "rtklibSolutionBufferBytes"
        const val EXTRA_STORAGE_PROFILE_ID = "storageProfileId"
        const val EXTRA_STORAGE_KIND = "storageKind"
        const val EXTRA_STORAGE_TREE_URI = "storageTreeUri"
        const val EXTRA_RECORD_NTRIP_CORRECTION_INPUT = "recordNtripCorrectionInput"
        const val EXTRA_EXPORT_NMEA = "exportNmea"
        const val EXTRA_PPP_NMEA_GGA_QUALITY = "pppNmeaGgaQuality"
        const val EXTRA_EXPORT_JSON_SOLUTION = "exportJsonSolution"
        const val EXTRA_RECORD_REMOTE_BASE_RAW = "recordRemoteBaseRaw"
        const val EXTRA_ENABLE_MOCK_LOCATION = "enableMockLocation"
        const val EXTRA_MOCK_LOCATION_RATE_HZ = "mockLocationRateHz"
        const val EXTRA_SOLUTION_POLICY_PROFILE_ID = "solutionPolicyProfileId"
        const val EXTRA_SOLUTION_SCREEN_POLICY = "solutionScreenPolicy"
        const val EXTRA_SOLUTION_MOCK_POLICY = "solutionMockPolicy"
        const val EXTRA_COORDINATE_SOURCE = "coordinateSource"
        const val EXTRA_BASE_POSITION_JSON = "basePositionJson"
        const val EXTRA_BASE_COORDINATE_ID = "baseCoordinateId"
        const val EXTRA_BASE_COORDINATE_NAME = "baseCoordinateName"
        const val EXTRA_BASE_COORDINATE_METHOD = "baseCoordinateMethod"
        const val EXTRA_BASE_CASTER_UPLOAD_ENABLED = "baseCasterUploadEnabled"
        const val EXTRA_BASE_CASTER_UPLOAD_HOST = "baseCasterUploadHost"
        const val EXTRA_BASE_CASTER_UPLOAD_PORT = "baseCasterUploadPort"
        const val EXTRA_BASE_CASTER_UPLOAD_TRANSPORT_MODE = "baseCasterUploadTransportMode"
        const val EXTRA_BASE_CASTER_UPLOAD_TLS_VERIFICATION = "baseCasterUploadTlsVerification"
        const val EXTRA_BASE_CASTER_UPLOAD_UNSAFE_TLS_ACKNOWLEDGED = "baseCasterUploadUnsafeTlsAcknowledged"
        const val EXTRA_BASE_CASTER_UPLOAD_MOUNTPOINT = "baseCasterUploadMountpoint"
        const val EXTRA_BASE_CASTER_UPLOAD_USERNAME = "baseCasterUploadUsername"
        const val EXTRA_BASE_CASTER_UPLOAD_USERNAME_PRESENT = "baseCasterUploadUsernamePresent"
        const val EXTRA_BASE_CASTER_UPLOAD_SECRET_REF = "baseCasterUploadSecretRef"
        const val EXTRA_BASE_CASTER_UPLOAD_PASSWORD = "baseCasterUploadPassword"
        const val EXTRA_BASE_CASTER_UPLOAD_PROTOCOL_POLICY = "baseCasterUploadProtocolPolicy"
        const val EXTRA_BASE_CASTER_UPLOAD_RETRY_MODE = "baseCasterUploadRetryMode"
        const val EXTRA_BASE_CASTER_UPLOAD_FIXED_RECONNECT_DELAY_SECONDS = "baseCasterUploadFixedReconnectDelaySeconds"
        const val EXTRA_BASE_CASTER_UPLOAD_ADAPTIVE_INITIAL_DELAY_SECONDS = "baseCasterUploadAdaptiveInitialDelaySeconds"
        const val EXTRA_BASE_CASTER_UPLOAD_ADAPTIVE_MAX_DELAY_SECONDS = "baseCasterUploadAdaptiveMaxDelaySeconds"
        const val EXTRA_BASE_CASTER_UPLOAD_STOP_AFTER_FAILURES_ENABLED = "baseCasterUploadStopAfterFailuresEnabled"
        const val EXTRA_BASE_CASTER_UPLOAD_STOP_AFTER_CONSECUTIVE_FAILURES =
            "baseCasterUploadStopAfterConsecutiveFailures"
        const val EXTRA_BASE_CASTER_UPLOAD_SAFETY_RULES_ENABLED = "baseCasterUploadSafetyRulesEnabled"
        const val EXTRA_BASE_CASTER_UPLOAD_SAFETY_RULES_FORCED = "baseCasterUploadSafetyRulesForced"
        const val EXTRA_BASE_CASTER_UPLOAD_SAFETY_MAX_BITRATE_KBPS = "baseCasterUploadSafetyMaxBitrateKbps"
        const val EXTRA_BASE_CASTER_UPLOAD_SAFETY_BITRATE_WINDOW_SECONDS =
            "baseCasterUploadSafetyBitrateWindowSeconds"
        const val EXTRA_BASE_CASTER_UPLOAD_SAFETY_MAX_SESSION_UPLOAD_MB = "baseCasterUploadSafetyMaxSessionUploadMb"
        const val EXTRA_BASE_CASTER_UPLOAD_FINAL_STATUS = "baseCasterUploadFinalStatus"
        const val EXTRA_VALIDATION_SUMMARY = "validationSummary"
        const val EXTRA_EXPECTED_ARTIFACTS = "expectedArtifacts"
        const val EXTRA_SETUP_TOKEN = "setupToken"
        const val EXTRA_SETTINGS_SET_NAME = "settingsSetName"
        const val EXTRA_SETTINGS_COMMAND_PROFILE_NAME = "settingsCommandProfileName"
        const val EXTRA_SETTINGS_USB_BAUD_PROFILE_NAME = "settingsUsbBaudProfileName"
        const val EXTRA_SETTINGS_NTRIP_CASTER_PROFILE_NAME = "settingsNtripCasterProfileName"
        const val EXTRA_SETTINGS_RECORDING_OUTPUT_PROFILE_NAME = "settingsRecordingOutputProfileName"
        const val EXTRA_SETTINGS_STORAGE_PROFILE_NAME = "settingsStorageProfileName"

        const val EXTRA_STATE_RUNNING = "running"
        const val EXTRA_STATE_SETUP_SESSION_ID = "setupSessionId"
        const val EXTRA_STATE_SETUP_REVISION = "setupRevision"
        const val EXTRA_STATE_SETUP_REQUEST_ID = "setupRequestId"
        const val EXTRA_STATE_SETUP_ACCEPTED = "setupAccepted"
        const val EXTRA_STATE_SETUP_MESSAGE = "setupMessage"
        const val EXTRA_STATE_WORKFLOW_LABEL = "workflowLabel"
        const val EXTRA_STATE_RECEIVER_LABEL = "receiverLabel"
        const val EXTRA_STATE_RECEIVER_FAMILY = "receiverFamily"
        const val EXTRA_STATE_STORAGE_LABEL = "storageLabel"
        const val EXTRA_STATE_SESSION_PATH = "sessionPath"
        const val EXTRA_STATE_SETTINGS_SET_LABEL = "settingsSetLabel"
        const val EXTRA_STATE_SETTINGS_COMMAND_PROFILE_LABEL = "settingsCommandProfileLabel"
        const val EXTRA_STATE_SETTINGS_BAUD_PROFILE_LABEL = "settingsBaudProfileLabel"
        const val EXTRA_STATE_SETTINGS_NTRIP_CASTER_PROFILE_LABEL = "settingsNtripCasterProfileLabel"
        const val EXTRA_STATE_SETTINGS_RECORDING_OUTPUT_PROFILE_LABEL = "settingsRecordingOutputProfileLabel"
        const val EXTRA_STATE_SETTINGS_STORAGE_PROFILE_LABEL = "settingsStorageProfileLabel"
        const val EXTRA_STATE_RX_BYTES = "receiverRxBytes"
        const val EXTRA_STATE_TX_BYTES = "txToReceiverBytes"
        const val EXTRA_STATE_CORRECTION_BYTES = "correctionInputBytes"
        const val EXTRA_STATE_RECEIVER_BYTES_RECEIVED = "receiverBytesReceived"
        const val EXTRA_STATE_OBSERVATION_STORAGE = "observationStorage"
        const val EXTRA_STATE_NMEA_BYTES = "nmeaBytes"
        const val EXTRA_STATE_SESSION_TOTAL_BYTES = "sessionTotalBytes"
        const val EXTRA_STATE_NTRIP = "ntripState"
        const val EXTRA_STATE_NTRIP_SWITCH_MESSAGE = "ntripSwitchMessage"
        const val EXTRA_STATE_NTRIP_SWITCH_PENDING = "ntripSwitchPending"
        const val EXTRA_STATE_NTRIP_HANDOVER_PHASE = "ntripHandoverPhase"
        const val EXTRA_STATE_DISCOVERY_ROVER_LAT = "discoveryRoverLat"
        const val EXTRA_STATE_DISCOVERY_ROVER_LON = "discoveryRoverLon"
        const val EXTRA_STATE_DISCOVERY_ROVER_RECEIPT = "discoveryRoverReceiptElapsed"
        const val EXTRA_STATE_NTRIP_TRANSPORT_MODE = "ntripTransportMode"
        const val EXTRA_STATE_UPLOAD_TRANSPORT_MODE = "uploadTransportMode"
        const val EXTRA_STATE_NTRIP_URL = "ntripUrl"
        const val EXTRA_STATE_NTRIP_TRANSFERRED = "ntripTransferred"
        const val EXTRA_STATE_NTRIP_RATES = "ntripRates"
        const val EXTRA_STATE_NTRIP_STATION_ID = "ntripStationId"
        const val EXTRA_STATE_NTRIP_BASE_LAT_LON = "ntripBaseLatLon"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_STATE = "baseCasterUploadState"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_URL = "baseCasterUploadUrl"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_BYTES = "baseCasterUploadBytes"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_DROPPED_BYTES = "baseCasterUploadDroppedBytes"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_LAST_ERROR = "baseCasterUploadLastError"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_BITRATE_KBPS = "baseCasterUploadBitrateKbps"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_RTCM_HZ = "baseCasterUploadRtcmHz"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_MESSAGE_RATES = "baseCasterUploadMessageRates"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_RETRY_MODE = "baseCasterUploadStateRetryMode"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_RETRY_DELAY_SECONDS = "baseCasterUploadRetryDelaySeconds"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_CONSECUTIVE_FAILURES = "baseCasterUploadConsecutiveFailures"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_ENABLED = "baseCasterUploadSafetyEnabled"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_FORCED = "baseCasterUploadSafetyForced"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_MAX_BITRATE_KBPS = "baseCasterUploadStateSafetyMaxBitrateKbps"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_BITRATE_WINDOW_SECONDS =
            "baseCasterUploadStateSafetyBitrateWindowSeconds"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_MAX_SESSION_UPLOAD_MB =
            "baseCasterUploadStateSafetyMaxSessionUploadMb"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_NO_DATA_TIMEOUT_SECONDS = "baseCasterUploadNoDataTimeoutSeconds"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_STOP_AFTER_CONSECUTIVE_FAILURES =
            "baseCasterUploadStateStopAfterConsecutiveFailures"
        const val EXTRA_STATE_BASE_CASTER_UPLOAD_STOP_REASON = "baseCasterUploadStopReason"
        const val EXTRA_STATE_RTKLIB_STATE = "rtklibState"
        const val EXTRA_STATE_RTKLIB_ROUTE_PLAN = "rtklibRoutePlan"
        const val EXTRA_STATE_RTKLIB_SNAPSHOT_ID = "rtklibSnapshotId"
        const val EXTRA_STATE_RTKLIB_LAST_ERROR = "rtklibLastError"
        const val EXTRA_STATE_RTKLIB_FIX_CLASS = "rtklibFixClass"
        const val EXTRA_STATE_RTKLIB_SOLUTION_AGE_MS = "rtklibSolutionAgeMs"
        const val EXTRA_STATE_RTKLIB_LAT_LON = "rtklibLatLon"
        const val EXTRA_STATE_RTKLIB_ELLIPSOIDAL_HEIGHT = "rtklibEllipsoidalHeight"
        const val EXTRA_STATE_RTKLIB_ACCURACY_HV = "rtklibAccuracyHv"
        const val EXTRA_STATE_RTKLIB_ROVER_QUEUE_BYTES = "rtklibRoverQueueBytes"
        const val EXTRA_STATE_RTKLIB_CORRECTION_QUEUE_BYTES = "rtklibCorrectionQueueBytes"
        const val EXTRA_STATE_RTKLIB_DROPPED_ROVER_BYTES = "rtklibDroppedRoverBytes"
        const val EXTRA_STATE_RTKLIB_DROPPED_CORRECTION_BYTES = "rtklibDroppedCorrectionBytes"
        const val EXTRA_STATE_RTKLIB_DECODED_ROVER_EPOCHS = "rtklibDecodedRoverEpochs"
        const val EXTRA_STATE_RTKLIB_DECODED_CORRECTION_MESSAGES = "rtklibDecodedCorrectionMessages"
        const val EXTRA_STATE_RTKLIB_OUTPUT_NMEA_LINES = "rtklibOutputNmeaLines"
        const val EXTRA_STATE_RTKLIB_OUTPUT_POS_LINES = "rtklibOutputPosLines"
        const val EXTRA_STATE_SATELLITE_MONITOR_ENGINE = "satelliteMonitorEngine"
        const val EXTRA_STATE_SATELLITE_MONITOR_SOURCES = "satelliteMonitorSources"
        const val EXTRA_STATE_SATELLITE_MONITOR_GROUPS = "satelliteMonitorGroups"
        const val EXTRA_STATE_SATELLITE_MONITOR_MESSAGE = "satelliteMonitorMessage"
        const val EXTRA_STATE_GGA_FIX_QUALITY = "ggaFixQuality"
        const val EXTRA_STATE_BESTNAV_POSITION_TYPE = "bestnavPositionType"
        const val EXTRA_STATE_PPP_STATUS = "pppStatus"
        const val EXTRA_STATE_RECEIVER_RTK_STATUS = "receiverRtkStatus"
        const val EXTRA_STATE_RTK_POSITION_TYPE = "rtkPositionType"
        const val EXTRA_STATE_RTK_CALCULATE_STATUS = "rtkCalculateStatus"
        const val EXTRA_STATE_RTK_CALCULATE_STATUS_DESCRIPTION = "rtkCalculateStatusDescription"
        const val EXTRA_STATE_RTCM_LAST_MESSAGE_ID = "rtcmLastMessageId"
        const val EXTRA_STATE_RTCM_LAST_BASE_ID = "rtcmLastBaseId"
        const val EXTRA_STATE_CORRECTION_LAST_UPDATED_AT = "correctionLastUpdatedAtMillis"
        const val EXTRA_STATE_LAT_LON = "latLon"
        const val EXTRA_STATE_ELLIPSOIDAL_HEIGHT = "ellipsoidalHeight"
        const val EXTRA_STATE_ALTITUDE = "altitude"
        const val EXTRA_STATE_BASE_CANDIDATE_LAT = "baseCandidateLatDeg"
        const val EXTRA_STATE_BASE_CANDIDATE_LON = "baseCandidateLonDeg"
        const val EXTRA_STATE_BASE_CANDIDATE_ELLIPSOIDAL_HEIGHT = "baseCandidateEllipsoidalHeightM"
        const val EXTRA_STATE_BASE_CANDIDATE_MSL_ALTITUDE = "baseCandidateMslAltitudeM"
        const val EXTRA_STATE_UTC_TIME = "utcTime"
        const val EXTRA_STATE_SATELLITES = "satellites"
        const val EXTRA_STATE_PDOP = "pdop"
        const val EXTRA_STATE_HDOP_VDOP = "hdopVdop"
        const val EXTRA_STATE_HORIZONTAL_ACCURACY = "horizontalAccuracy"
        const val EXTRA_STATE_LAT_ERROR = "latError"
        const val EXTRA_STATE_LON_ERROR = "lonError"
        const val EXTRA_STATE_VERTICAL_ACCURACY = "verticalAccuracy"
        const val EXTRA_STATE_DIFFERENTIAL_AGE = "differentialAge"
        const val EXTRA_STATE_BASELINE = "baseline"
        const val EXTRA_STATE_RTCM_FRAMES = "rtcmFrames"
        const val EXTRA_STATE_ERROR = "lastError"
        const val EXTRA_STATE_ERROR_TRANSFER_INCIDENT = "errorTransferIncident"
        const val EXTRA_STATE_SOLUTION_SAVING_FAILED = "solutionSavingFailed"
        const val EXTRA_STATE_SOLUTION_SAVING_GENERATION = "solutionSavingGeneration"
        const val EXTRA_STATE_FAILED_SOLUTION_FILES = "failedSolutionFiles"
        const val EXTRA_STATE_LIFECYCLE = "lifecycle"
        const val EXTRA_STATE_ERROR_CATEGORY = "errorCategory"
        const val EXTRA_STATE_ERROR_SEVERITY = "errorSeverity"
        const val EXTRA_STATE_RAW_ACTIVE = "rawRecordingActive"
        const val EXTRA_STATE_CORRECTIONS_ACTIVE = "correctionsActive"
        const val EXTRA_STATE_UM980_FREQUENCY = "um980Frequency"
        const val EXTRA_STATE_UM980_MODE = "um980Mode"
        const val EXTRA_STATE_BEST_SOLUTION_SOURCE = "bestSolutionSource"
        const val EXTRA_STATE_BEST_SOLUTION_FIX = "bestSolutionFix"
        const val EXTRA_STATE_MOCK_LOCATION_SOLUTION_AGE_MS = "mockLocationSolutionAgeMs"
        const val EXTRA_STATE_MOCK_LOCATION_SOURCE_ENGINE = "mockLocationSourceEngine"
        const val EXTRA_STATE_BASE_AVERAGE_SUMMARY = "baseAverageSummary"
        const val EXTRA_STATE_BASE_AVERAGE_WARNING = "baseAverageWarning"
        const val EXTRA_STATE_BASE_AVERAGE_ACTIVE = "baseAverageActive"
        const val EXTRA_STATE_BASE_AVERAGE_LAT = "baseAverageLatDeg"
        const val EXTRA_STATE_BASE_AVERAGE_LON = "baseAverageLonDeg"
        const val EXTRA_STATE_BASE_AVERAGE_HEIGHT = "baseAverageHeightM"
        const val EXTRA_STATE_BASE_AVERAGE_MSL_ALTITUDE = "baseAverageMslAltitudeM"
        const val EXTRA_STATE_BASE_AVERAGE_SAMPLE_COUNT = "baseAverageSampleCount"
        const val EXTRA_STATE_MOCK_LOCATION_STATE = "mockLocationState"
        const val EXTRA_STATE_MOCK_LOCATION_INTERVAL_MS = "mockLocationIntervalMs"
        const val EXTRA_STATE_MOCK_LOCATION_RATE_HZ = "mockLocationRateHz"
        const val EXTRA_STATE_MOCK_GPS_ENABLED = "mockGpsEnabled"
        const val EXTRA_STATE_MOCK_GPS_PHASE = "mockGpsPhase"
        const val EXTRA_STATE_MOCK_GPS_GENERATION = "mockGpsGeneration"
        const val EXTRA_STATE_MOCK_GPS_SESSION_ID = "mockGpsSessionId"
        const val EXTRA_STATE_MOCK_GPS_REVISION = "mockGpsRevision"
        const val EXTRA_STATE_MOCK_GPS_ISSUE = "mockGpsIssue"
        const val EXTRA_STATE_MOCK_GPS_RECOVERY_ACTION = "mockGpsRecoveryAction"
        const val EXTRA_STATE_MOCK_GPS_RECOVERY_TOKEN = "mockGpsRecoveryToken"
        const val EXTRA_STATE_UBLOX_FREQUENCY = "ubloxFrequency"

        private const val CHANNEL_ID = RecordingNotificationRuntime.CHANNEL_ID
        private const val NOTIFICATION_ID = RecordingNotificationRuntime.NOTIFICATION_ID
        private const val NOTIFICATION_UPDATE_INTERVAL_MILLIS = 1_000L
        private const val READ_BUFFER_BYTES = 16 * 1024
        private const val ROUTINE_STATE_BROADCAST_INTERVAL_MILLIS = 250L
        private const val PROFILE_DRAIN_MILLIS = 2000L
        private const val SAVE_CONFIG_OK_TIMEOUT_MILLIS = 3_000L
        private const val DEFAULT_UM980_FREQUENCY_DISPLAY =
            "Frequency BESTNAV/GGA/PPPNAV/ADRNAV/RTKSTATUS/OBSVM -/-/-/-/-/- Hz"
        private const val DEFAULT_UBLOX_FREQUENCY_DISPLAY =
            "Frequency RAWX/SFRBX/TM2/NAV-PVT/NAV-SAT/NAV-DOP/GGA -/-/-/-/-/-/- Hz"
        private const val UBLOX_NAV_SAT_FRESH_MILLIS = 5_000L

        fun stopIntent(context: Context): Intent =
            Intent(context, RecordingForegroundService::class.java).setAction(ACTION_STOP)

        fun confirmedStopIntent(context: Context, requestId: String): Intent =
            stopIntent(context).putExtra(EXTRA_STOP_CONFIRMATION, requestId)

        fun fixedBaseStopIntent(context: Context, ownerId: String): Intent =
            stopIntent(context).putExtra(EXTRA_STOP_ORIGIN, "FIXED_BASE_TRANSITION")
                .putExtra(EXTRA_STOP_OWNER, ownerId)

        fun mockLocationUpdateIntent(
            context: Context,
            enabled: Boolean,
            rateHz: Int,
        ): Intent =
            Intent(context, RecordingForegroundService::class.java)
                .setAction(ACTION_UPDATE_MOCK_LOCATION)
                .putExtra(EXTRA_ENABLE_MOCK_LOCATION, enabled)
                .putExtra(EXTRA_MOCK_LOCATION_RATE_HZ, rateHz)
    }

    private data class OpenedRecordingSession(
        val displayPath: String,
        val writers: RecordingSessionWriters,
    )
}

private const val RTCM_STATUS_RECENT_MILLIS = 10_000L
private const val RTK_EVIDENCE_RECENT_MILLIS = 10_000L
private const val RTK_STALE_DIFFERENTIAL_AGE_SECONDS = 5.0
private const val PROVISIONAL_FAULT_PROOF_GRACE_MS = 500L

private fun RunningSetupSnapshot.mockRequest(omitSatelliteExtras: Boolean) = MockGpsRequest(
    sessionId, revision, config.recording.enableMockLocation, config.recording.mockLocationRateHz, omitSatelliteExtras,
)

/** The physical read origin is independent of mock eligibility and survives a soft stall. */
private class ReceiverAdvisoryRead(
    val mockStamp: MockReceiverReadStamp?,
    val physicalGeneration: Long,
    val verification: ReceiverHandleVerification,
    val alarmRoverReceipts: MockRoverEpochs? = null,
) {
    private val transitionOrigin = Any()
    @Volatile private var promoted = false
    @Volatile var correctionClock: RoverEpoch? = null
    // Health state confined to the read fence.
    var configuredAt: Long? = null
    var lastRawEnd = -1L
    var checkedEnd = -1L
    var checkedGap = 0L
    var gapReported = false
    var lastVerifiedMs = Long.MIN_VALUE
    var recoveryAfterOffset = -1L
    @Volatile var provisionalFaultAfterOffset = -1L
    @Volatile var retryAfterFaultAt: Long? = null
    val livePositionOrder = LiveReceiverPositionOrder()
    @Volatile private var firstLiveCheck = Long.MAX_VALUE

    fun markFirstLiveCheck(start: Long) {
        firstLiveCheck = minOf(firstLiveCheck, start)
    }

    fun ownsLiveFrame(frame: CheckedReceiverFrame): Boolean =
        frame.start >= firstLiveCheck && (frame.firstRead == null || frame.firstRead.origin === this)

    fun origin(): Any = if (promoted) this else transitionOrigin
    fun readTag(): Long = mockStamp?.readTag() ?: 0L
    fun promote() {
        mockStamp?.promote()
        promoted = true
    }
}

internal class ReceiverHandleVerification(
    family: String,
    private val generation: Long,
    private val admission: RoverAdmission,
    executor: java.util.concurrent.Executor,
    private val policy: ReceiverStreamPolicy,
    elapsedMs: () -> Long,
    delay: (Long) -> Boolean,
    onCheckedRead: (CheckedReceiverRead) -> Unit = {},
) : AutoCloseable {
    data class Receipt(val end: Long, val receivedMs: Long)
    private data class RecoveryRx(val boundary: RxRecoveryBoundary, val first: Receipt)

    val framingFence = ReceiverFramingFence()
    val proof = ProvisionalReceiverProof(family, generation, admission, executor, elapsedMs, delay,
        framingFence, authorityHasGap = ::authorityHasGap)
    private val observer = if (policy.opaque) null else ReceiverVerificationTap(
        family, executor, continuous = true, framingFence = framingFence, onFramedRead = { read ->
            proof.offerChecked(read)
            onCheckedRead(read)
        },
    )
        .apply { arm(generation, OBSERVE, admission.observedEnd(), policy) }
    @Volatile private var closed = false
    @Volatile private var recoveryBoundary: RxRecoveryBoundary? = null
    @Volatile private var recoveryRx: RecoveryRx? = null
    @Volatile var latestRx: Receipt? = null
        private set
    @Volatile var firstRx: Receipt? = null
        private set

    private fun authorityHasGap(): Boolean = observer?.hasVerificationGap(OBSERVE) == true

    fun readToken(): Long = if (closed) 0 else proof.readToken().takeIf { it > 0 } ?: OBSERVE
    fun retryEvidence(afterFaultOffset: Long, receivedBefore: Long? = null): ProvisionalRetryEvidence =
        proof.retryEvidence(policy.silenceMs, afterFaultOffset, receivedBefore)
    fun progress(): ReceiverVerificationTap.Progress? = observer?.progress()
    fun droppedInput(): Boolean = observer?.droppedInput() == true
    fun cannotEstablishBoundary(): Boolean = observer?.cannotEstablishBoundary() == true
    fun beginSameHandleRecovery(now: Long): Long {
        val boundary = admission.beginRecovery(generation, now)
        recoveryBoundary = boundary
        return boundary.afterOffset
    }
    fun firstSameHandleRecoveryRx(): Receipt? = recoveryRx?.takeIf { it.boundary === recoveryBoundary }?.first
    fun finishSameHandleRecovery() {
        val boundary = recoveryBoundary ?: return
        admission.finishRecovery(boundary)
        recoveryBoundary = null
    }

    fun offer(attempt: Long, admitted: RxAdmission, receivedMs: Long, bytes: ByteArray,
        readStamp: Long = 0, origin: Any? = null, publicationLease: Any? = null) {
        if (closed) return
        val receipt = Receipt(admitted.rxEnd, receivedMs)
        if (firstRx == null) firstRx = receipt
        admitted.recovery?.let { boundary ->
            if (recoveryRx?.boundary !== boundary && receivedMs >= boundary.armedAtMillis) {
                recoveryRx = RecoveryRx(boundary, receipt)
            }
        }
        latestRx = receipt
        observer?.offer(OBSERVE, admitted, receivedMs, bytes, readStamp = readStamp, origin = origin,
            proofToken = attempt, publicationLease = publicationLease)
        if (observer == null && attempt != OBSERVE) proof.offer(attempt, admitted, receivedMs, bytes)
    }

    override fun close() {
        closed = true
        finishSameHandleRecovery()
        proof.close()
        observer?.close()
    }

    private companion object {
        const val OBSERVE = Long.MAX_VALUE
    }
}

/** One stamp per runtime. Changes atomically fence the feed without entering mock admission. */
internal class MockReceiverReadStamp(private val feed: MockFixFeed) {
    private val initial = feed.connection()
    private val owner = Any()

    fun promote() {
        if (initial.phase == MockFixFeed.Phase.UNOWNED) {
            feed.changeConnection(initial, initial.copy(owner = owner, phase = MockFixFeed.Phase.ACTIVE))
        }
    }
    fun stamp(): Long = readTag().coerceAtLeast(0L)
    fun readTag(): Long {
        val current = feed.connection()
        if (current.owner !== owner) return 0L
        return if (current.phase == MockFixFeed.Phase.ACTIVE) current.generation else -current.generation
    }

    // Negative tags only identify a recovery proof on this runtime. Neither
    // the frame proving recovery nor other reads already in flight are eligible.
    fun suspendForStall(observed: Long): Boolean {
        val current = feed.connection()
        return current.owner === owner && current.phase == MockFixFeed.Phase.ACTIVE &&
            current.generation == observed && feed.changeConnection(current,
                current.copy(generation = current.generation + 1, phase = MockFixFeed.Phase.STALLED))
    }

    fun resumeAfterProof(observed: Long): Boolean {
        val current = feed.connection()
        return current.owner === owner && current.phase == MockFixFeed.Phase.STALLED &&
            -current.generation == observed && feed.changeConnection(current, current.copy(phase = MockFixFeed.Phase.ACTIVE))
    }

    fun retire(): Boolean {
        // The only concurrent change while holding the USB fence is session retirement,
        // which also clears ownership, so a failed CAS is already an invalidation.
        val current = feed.connection()
        return current.owner === owner && feed.changeConnection(current,
            MockFixFeed.Connection(current.generation + 1, null, MockFixFeed.Phase.UNOWNED))
    }
}

internal class RecordingMockSession(
    val initial: MockGpsRequest,
    val policy: SolutionSourcePolicy,
    rtklibEnabled: Boolean,
    private val controller: MockGpsController?,
    nowMs: () -> Long,
) {
    val feed = MockFixFeed(policy)
    private val roverEpochs = if (rtklibEnabled &&
        (policy == SolutionSourcePolicy.AUTO_BEST || policy == SolutionSourcePolicy.RTKLIB_ONLY ||
            policy == SolutionSourcePolicy.RTKLIB_PREFERRED)
    ) MockRoverEpochs(nowMs) else null
    @Volatile var accepted: MockGpsRequest? = null
        private set

    fun admit(request: MockGpsRequest): Boolean {
        if (runCatching { controller?.request(request) }.getOrNull() != true) return false
        accepted = request
        return true
    }

    fun newReadStamp() = MockReceiverReadStamp(feed)
    fun disconnect() = feed.disconnect()
    fun retire() {
        disconnect()
        runCatching { controller?.retire(initial.sessionId) }
    }

    fun unavailableStatus() = MockGpsStatus(
        initial.sessionId, initial.revision,
        if (initial.enabled) MockGpsPhase.FAILED else MockGpsPhase.OFF,
        issue = MockGpsIssue.UNAVAILABLE.takeIf { initial.enabled },
        receiverGeneration = feed.generation(),
    )

    fun notifyFeed() {
        val request = accepted ?: return
        if (request.enabled) controller?.offerFeed(request.sessionId, request.revision, feed)
    }

    fun recordRover(bytes: ByteArray, generation: Long, receivedMs: Long) {
        if (accepted?.enabled != true) return
        roverEpochs?.record(bytes, generation, receivedMs)
    }

    // The correction owner and advisory lanes serialize native publications and withdrawal.
    // Read the current worker inside this lock so a retired worker cannot re-enter the feed.
    @Synchronized
    fun refreshNative(receiverFamily: String, currentWorker: () -> RtklibWorker?) {
        if (accepted?.enabled != true) return
        val epochs = roverEpochs ?: return
        val worker = currentWorker() ?: return
        val generation = feed.generation()
        val solution = worker.latestMockSolution()
        val candidate = solution?.let { RtklibSolutionCandidateMapper.toCandidate(it, receiverFamily) }
        val proof = solution?.mockProvenance
        if (candidate == null || proof == null) {
            feed.invalidateNative(generation)
        } else if (proof.generation == generation) {
            epochs.offerNative(feed, candidate, proof)
        }
    }

    @Synchronized
    fun invalidateNativeSolution() = feed.invalidateNative(feed.generation())
}

/** Advisory-worker-only context; set by AsyncAdvisoryFanout before processing a chunk. */
private class MockAdvisoryRead(private val session: RecordingMockSession?) {
    private var inputStart = 0L
    private val uploadBoundary = ReceiverUploadBoundary()
    private var frameReceivedMs: Long? = null
    private var frameLease: MockGpsRequest? = null
    var receiverFrameReceivedMillis: Long? = null
        private set
    var checkedFrameEnd: Long? = null
        private set
    private var receiverFrameReadTag = 0L
    lateinit var context: AdvisoryReadContext
        private set
    val generation get() = context.generation.coerceAtLeast(0L)

    fun beginChunk(read: AdvisoryReadContext) {
        if (::context.isInitialized) {
            inputStart += context.byteCount
            if (read.admission?.usbGeneration != context.admission?.usbGeneration || read.gapBefore) {
                uploadBoundary.reset()
            }
        }
        context = read
        checkedFrameEnd = null
        uploadBoundary.observe(inputStart, read.admission != null && read.origin is ReceiverAdvisoryRead)
    }

    fun forCheckedFrames(): MockAdvisoryRead = MockAdvisoryRead(session)

    fun beginCheckedFrame(read: CheckedReceiverRead, frame: CheckedReceiverFrame, owner: Any) {
        val first = frame.firstRead
        val originalTag = first?.generationTag ?: 0L
        context = AdvisoryReadContext(owner, originalTag, read.lastRead.elapsedMs, frame.record.bytes.size,
            gapBefore = false, admission = read.admission)
        checkedFrameEnd = frame.end
        receiverFrameReceivedMillis = first?.elapsedMs
        receiverFrameReadTag = originalTag
        frameLease = first?.publicationLease as? MockGpsRequest
        frameReceivedMs = first?.elapsedMs?.takeIf { originalTag > 0 && frameLease?.enabled == true }
    }

    fun frameStartedOnPromotedReceiver(startInInput: Int): Boolean =
        uploadBoundary.ownsFrame(inputStart + startInInput)

    inline fun offer(candidate: SolutionCandidate, sourceTime: () -> MockDeviceTime?, fresh: Boolean = true) {
        val active = session ?: return
        val request = active.accepted ?: return
        if (active.policy == SolutionSourcePolicy.OFF) return
        // No provable fix UTC/epoch for this frame; leave primary/export data alone.
        val time = sourceTime() ?: return
        // While Off, remember only the source epoch so replay cannot acquire a fresh receipt.
        val receipt = frameReceivedMs.takeIf { fresh && request.enabled && request === frameLease }
        active.feed.observeDevice(candidate, generation, receipt, time)
    }

    fun recordAlarmRoverReceipt(frame: ByteArray): MockRoverEpochs.Receipt? {
        val origin = context.origin as? ReceiverAdvisoryRead ?: return null
        val receipt = receiverFrameReceivedMillis ?: return null
        val tag = receiverFrameReadTag
        if (context.admission?.usbGeneration != origin.physicalGeneration ||
            tag <= 0 || tag != context.generation || tag != origin.readTag()) return null
        return origin.alarmRoverReceipts?.recordReceipt(frame, tag, receipt)
    }

    fun recordRover(frame: ByteArray, receiverFamily: String, currentWorker: () -> RtklibWorker?) {
        session?.let {
            if (it.accepted?.enabled != true) return
            val receipt = frameReceivedMs.takeIf { _ -> it.accepted === frameLease }
            it.recordRover(frame, if (receipt == null) 0L else generation, receipt ?: context.receivedMillis)
            // The solver can callback before the advisory parser reaches this observation.
            it.refreshNative(receiverFamily, currentWorker)
        }
    }
}

private fun Intent.solutionSourcePolicyExtra(name: String): SolutionSourcePolicy =
    runCatching {
        SolutionSourcePolicy.valueOf(getStringExtra(name).orEmpty())
    }.getOrDefault(SolutionSourcePolicy.AUTO_BEST)

internal fun recordingReceiverFamily(receiverProfileId: String?, commandReceiverFamily: String?): String {
    val id = commandReceiverFamily?.takeIf { it.isNotBlank() } ?: receiverProfileId
    if (id.isNullOrBlank()) return ""
    val normalized = id.lowercase()
    return when {
        normalized.startsWith("ublox") -> "ublox"
        normalized.startsWith("um980") || normalized.startsWith("unicore") -> "um980"
        else -> normalized.substringBefore('-')
    }
}

internal fun sessionReceiverDriverId(receiverProfileId: String?, commandReceiverFamily: String?): String {
    val commandFamily = commandReceiverFamily?.takeIf { it.isNotBlank() }
    val receiverProfile = receiverProfileId?.takeIf { it.isNotBlank() }
    return commandFamily ?: receiverProfile ?: "unknown"
}

internal fun receiverRtkStatusAfterRtcmDecoded(
    previousStatus: String,
    lastReceiverRtkEvidenceAtMillis: Long?,
    nowMillis: Long,
): String {
    val hasRecentReceiverRtkEvidence = lastReceiverRtkEvidenceAtMillis
        ?.let { nowMillis - it < RTK_EVIDENCE_RECENT_MILLIS } == true
    return if (hasRecentReceiverRtkEvidence && previousStatus != "n/a" && previousStatus != "No RTCM") {
        previousStatus
    } else {
        "RTCM decoded"
    }
}

internal fun classifyReceiverRtkStatus(
    positionType: String?,
    solutionStatus: String?,
    calculateStatus: Int?,
    differentialAgeS: Double?,
    recentCorrectionInput: Boolean,
    recentReceiverRtcmDecoded: Boolean,
): String {
    if (differentialAgeS != null && differentialAgeS > RTK_STALE_DIFFERENTIAL_AGE_SECONDS) return "RTK stale"
    if (solutionStatus.equals("SOL_COMPUTED", ignoreCase = true)) {
        when (positionType?.uppercase()) {
            "NARROW_INT", "INS_RTKFIXED" -> return "RTK fixed"
            "NARROW_FLOAT", "IONOFREE_FLOAT", "L1_FLOAT", "INS_RTKFLOAT" -> return "RTK float"
        }
    }
    when (calculateStatus) {
        0 -> return when {
            recentReceiverRtcmDecoded -> "RTCM decoded, receiver pending"
            recentCorrectionInput -> "RTCM input, receiver pending"
            else -> "No RTCM"
        }
        1 -> return "Base obs insufficient"
        2 -> return "RTK stale"
        4 -> return "Rover obs insufficient"
    }
    if (solutionStatus == null && calculateStatus == 5) {
        when (positionType?.uppercase()) {
            "NARROW_INT", "INS_RTKFIXED" -> return "RTK fixed"
            "NARROW_FLOAT", "IONOFREE_FLOAT", "L1_FLOAT", "INS_RTKFLOAT" -> return "RTK float"
        }
    }
    return when (calculateStatus) {
        5 -> when {
            recentReceiverRtcmDecoded -> "RTCM decoded"
            recentCorrectionInput -> "RTCM input"
            else -> "n/a"
        }
        else -> when {
            recentReceiverRtcmDecoded -> "RTCM decoded"
            recentCorrectionInput -> "RTCM input"
            else -> "n/a"
        }
    }
}
