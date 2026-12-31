package com.cowork.preference.domain.webhook.service

import com.cowork.preference.domain.access.exception.ResourceAccessDeniedException
import com.cowork.preference.domain.access.projection.channel.entity.ChannelLifecycleProjection
import com.cowork.preference.domain.access.projection.channel.repository.ChannelLifecycleProjectionRepository
import com.cowork.preference.domain.access.service.ChannelAccessGuard
import com.cowork.preference.domain.webhook.entity.Webhook
import com.cowork.preference.domain.webhook.exception.WebhookRequestException
import com.cowork.preference.domain.webhook.model.WebhookOperation
import com.cowork.preference.domain.webhook.presentation.data.request.UpdateWebhookRequest
import com.cowork.preference.domain.webhook.repository.WebhookOperationRepository
import com.cowork.preference.domain.webhook.repository.WebhookRepository
import com.cowork.preference.domain.webhook.security.WebhookSecrets
import com.cowork.preference.domain.webhook.security.WebhookUrlSigner
import com.cowork.preference.domain.webhook.service.impl.ChangeWebhookSecurityModeServiceImpl
import com.cowork.preference.domain.webhook.service.impl.CreateWebhookServiceImpl
import com.cowork.preference.domain.webhook.service.impl.QueryWebhooksServiceImpl
import com.cowork.preference.domain.webhook.service.impl.RotateWebhookExecutionIdServiceImpl
import com.cowork.preference.domain.webhook.service.impl.UpdateWebhookServiceImpl
import com.cowork.preference.global.database.PreferenceTransactionManager
import com.cowork.preference.global.json.booleanOrNull
import com.cowork.preference.global.json.emptyJsonObject
import com.cowork.preference.global.json.integerOrNull
import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.json.stringOrNull
import com.cowork.preference.global.messaging.event.PreferenceEvent
import com.cowork.preference.global.outbox.repository.PreferenceOutboxRepository
import com.cowork.preference.global.projection.readiness.ProjectionReadinessView
import com.cowork.preference.global.security.RequesterContext
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Base64
import java.util.UUID

class WebhookServiceTest {

    private val repository = mockk<WebhookRepository>(relaxed = true)
    private val operationRepository = mockk<WebhookOperationRepository>(relaxed = true)
    private val channels = mockk<ChannelLifecycleProjectionRepository>()
    private val guard = mockk<ChannelAccessGuard>(relaxed = true)
    private val outbox = mockk<PreferenceOutboxRepository>(relaxed = true)
    private val transactionManager = mockk<PreferenceTransactionManager>()
    private val readiness = mockk<ProjectionReadinessView>()

    private val secrets = WebhookSecrets(Base64.getEncoder().encodeToString(ByteArray(32) { 7 }))
    private val urlSigner = WebhookUrlSigner("CwsLCwsLCwsLCwsLCwsLCwsLCwsLCwsLCwsLCwsLCws=")
    private val requester = RequesterContext(3)
    private val now = Instant.parse("2026-10-25T10:00:00Z")
    private val executionId = UUID.fromString("5b30857f-0bfa-48b5-ac0b-5c64e28078d1")
    private val nextExecutionId = UUID.fromString("6cf6eda2-99a4-4f45-9bc9-14292c607df0")
    private val original = Webhook(7, 11, "bot", null, false, null, true, false, 3, now, now, null, executionId)
    private lateinit var queryWebhooksService: QueryWebhooksService
    private lateinit var createWebhookService: CreateWebhookService
    private lateinit var updateWebhookService: UpdateWebhookService
    private lateinit var changeWebhookSecurityModeService: ChangeWebhookSecurityModeService
    private lateinit var rotateWebhookExecutionIdService: RotateWebhookExecutionIdService
    private var committed = false

    private fun patch(json: String): UpdateWebhookRequest = UpdateWebhookRequest(readJsonObject(json))

    private fun configureServices(signer: WebhookUrlSigner) {
        val access = WebhookAccess(guard, channels, repository, readiness)
        val replay = WebhookOperationReplay(repository, operationRepository, secrets)
        queryWebhooksService = QueryWebhooksServiceImpl(access, signer, repository)
        createWebhookService =
            CreateWebhookServiceImpl(access, replay, signer, repository, transactionManager, outbox, secrets)
        updateWebhookService = UpdateWebhookServiceImpl(access, signer, repository, transactionManager, outbox)
        changeWebhookSecurityModeService =
            ChangeWebhookSecurityModeServiceImpl(
                access,
                replay,
                signer,
                repository,
                transactionManager,
                outbox,
                secrets,
            )
        rotateWebhookExecutionIdService =
            RotateWebhookExecutionIdServiceImpl(access, replay, signer, repository, transactionManager, outbox)
    }

    @BeforeEach
    fun setup() {
        every { readiness.isReady } returns true
        coEvery { transactionManager.write<JsonObject>(any()) } coAnswers {
            firstArg<suspend () -> JsonObject>().invoke().also { committed = true }
        }
        coEvery { channels.findForUpdate(11) } returns
            ChannelLifecycleProjection(11, 2, false, now, false, "TEXT")
        coEvery { repository.findByIdForUpdate(7) } returns original
        coEvery { operationRepository.findByActorIdAndIdempotencyKey(any(), any()) } returns null
        coEvery { repository.now() } returns now
        configureServices(urlSigner)
    }

    @Test
    fun `웹훅 수정은 JSON 입력의 자료형과 필드별 오류 순서를 보존한다`() {
        val errors = mapOf(
            """{"isActive":"true"}""" to "isActive 값은 boolean이어야 합니다.",
            """{"name":null,"isActive":1}""" to "웹훅 이름은 1자 이상 100자 이하여야 합니다.",
            """{"avatarUrl":15}""" to "웹훅 아바타 주소는 512자 이하여야 합니다.",
            """{"extra":null,"name":null}""" to "지원하지 않는 웹훅 설정입니다.",
            """{"extra":true,"isSecure":null}""" to "보안 모드는 전용 API에서 변경해야 합니다.",
        )
        for ((input, message) in errors) {
            val error = assertThrows(WebhookRequestException::class.java) { patch(input).toPatch() }
            assertEquals(400, error.status)
            assertEquals(message, error.message)
        }
        val patched = patch("""{"avatarUrl":"new.png","isActive":false}""").toPatch().applyTo(original)
        assertEquals("new.png", patched.avatarUrl)
        assertFalse(patched.isActive)
    }

    @Test
    fun `보안 웹훅 생성은 hash와 암호화된 재생 응답만 저장한다`() = runBlocking {
        val event = slot<PreferenceEvent>()
        val response = slot<JsonObject>()
        val requestHash = slot<String>()
        val ciphertext = slot<String>()
        coEvery { repository.create(11, 3, any(), any()) } coAnswers {
            original.copy(isSecure = true, secretHash = arg(3))
        }
        coEvery { outbox.enqueue(capture(event)) } returns Unit
        coEvery {
            operationRepository.save(3, "create", capture(requestHash), capture(response), capture(ciphertext))
        } returns
            Unit
        val result = createWebhookService.execute(
            11,
            requester,
            buildJsonObject {
                put("name", "bot")
                put("isSecure", true)
            },
            "create",
        )
        val token = requireNotNull(result["token"].stringOrNull())
        assertEquals(executionId.toString(), result["executionId"].stringOrNull())
        assertEquals(executionId.toString(), event.captured.payload["executionId"].stringOrNull())
        assertEquals(32, Base64.getUrlDecoder().decode(token).size)
        assertEquals(WebhookSecrets.hash(token), event.captured.payload["secretHash"].stringOrNull())
        assertFalse(event.captured.payload.toString().contains(token))
        assertEquals(
            WebhookSecrets.hash("""CREATE:11:{"name":"bot","avatarUrl":null,"isSecure":true,"isActive":true}"""),
            requestHash.captured,
        )
        assertNull(response.captured["token"].stringOrNull())
        assertNull(response.captured["executionPath"].stringOrNull())
        assertNull(event.captured.payload["executionPath"].stringOrNull())
        assertEquals(urlSigner.executionPath(executionId.toString()), result["executionPath"].stringOrNull())
        assertFalse(ciphertext.captured.contains(token))
        assertTrue(committed)
    }

    @Test
    fun `발급한 웹훅 식별자가 JSON 안전 정수 범위를 넘으면 503을 반환하고 저장을 취소한다`() = runBlocking {
        coEvery { repository.create(11, 3, any(), null) } returns original.copy(id = 9_007_199_254_740_992L)

        val failure = runCatching {
            createWebhookService.execute(11, requester, buildJsonObject { put("name", "bot") }, "overflow")
        }.exceptionOrNull()

        assertEquals(503, (failure as? WebhookRequestException)?.status)
        assertFalse(committed)
        coVerify(exactly = 0) { outbox.enqueue(any()) }
        coVerify(exactly = 0) { operationRepository.save(3, "overflow", any(), any(), null) }
    }

    @Test
    fun `일반 수정은 null을 포함한 isSecure 존재를 거부한다`() = runBlocking {
        for (value in listOf(null, true, false)) {
            val failure = runCatching {
                updateWebhookService.execute(
                    11,
                    7,
                    requester,
                    patch(buildJsonObject { put("isSecure", value) }.toString()),
                )
            }.exceptionOrNull()
            assertEquals(400, (failure as WebhookRequestException).status)
        }
        coVerify(exactly = 0) { repository.updateDetails(any()) }
    }

    @Test
    fun `웹훅 수정 시 생략한 아바타는 유지하고 null로 지정한 아바타는 해제한다`() = runBlocking {
        val existing = original.copy(avatarUrl = "avatar")
        coEvery { repository.findByIdForUpdate(7) } returns existing
        coEvery { repository.updateDetails(any()) } coAnswers { firstArg<Webhook>() }

        val renamed = updateWebhookService.execute(11, 7, requester, patch("""{"name":"renamed"}"""))
        val cleared = updateWebhookService.execute(11, 7, requester, patch("""{"avatarUrl":null}"""))
        val unchanged = updateWebhookService.execute(11, 7, requester, patch("{}"))

        assertEquals("avatar", renamed["avatarUrl"].stringOrNull())
        assertNull(cleared["avatarUrl"].stringOrNull())
        assertEquals("avatar", unchanged["avatarUrl"].stringOrNull())
        coVerify(exactly = 1) { repository.updateDetails(existing.copy(name = "renamed")) }
        coVerify(exactly = 1) { repository.updateDetails(existing.copy(avatarUrl = null)) }
        coVerify(exactly = 2) { outbox.enqueue(any()) }
    }

    @Test
    fun `최초 전환은 즉시 허용하고 새 secret을 한 번 발급한다`() = runBlocking {
        coEvery { repository.changeMode(original, true, any(), now) } coAnswers {
            original.copy(isSecure = true, secretHash = arg(2), modeChangedAt = now)
        }
        val result = changeWebhookSecurityModeService.execute(
            11,
            7,
            requester,
            buildJsonObject { put("isSecure", true) },
            "first",
        )
        assertNotNull(result["token"].stringOrNull())
        assertEquals(urlSigner.executionPath(executionId.toString()), result["executionPath"].stringOrNull())
        assertEquals(executionId.toString(), result["executionId"].stringOrNull())
        coVerify(exactly = 1) { repository.changeMode(original, true, any(), now) }
        coVerify(exactly = 2) { guard.requireSettingsManager(11, requester) }
    }

    @Test
    fun `같은 모드는 cooldown 중에도 rotation과 timestamp 갱신 없이 성공한다`() = runBlocking {
        val current = original.copy(isSecure = true, secretHash = "a".repeat(64), modeChangedAt = now.minusSeconds(1))
        coEvery { repository.findByIdForUpdate(7) } returns current
        val result = changeWebhookSecurityModeService.execute(
            11,
            7,
            requester,
            buildJsonObject { put("isSecure", true) },
            "noop",
        )
        assertEquals(true, result["isSecure"].booleanOrNull())
        assertNull(result["token"].stringOrNull())
        coVerify(exactly = 0) { repository.changeMode(any(), any(), any(), any()) }
        coVerify(exactly = 0) { outbox.enqueue(any()) }
        coVerify(exactly = 0) { repository.now() }
    }

    @Test
    fun `30초 미만 전환 거절은 commit되고 같은 key는 시간이 지나도 거절을 재생한다`() = runBlocking {
        val current = original.copy(modeChangedAt = now.minusSeconds(10))
        val saved = slot<JsonObject>()
        val requestHash = slot<String>()
        coEvery { repository.findByIdForUpdate(7) } returns current
        coEvery {
            operationRepository.save(3, "cooldown", capture(requestHash), capture(saved), null)
        } returns
            Unit
        val failure = runCatching {
            changeWebhookSecurityModeService.execute(
                11,
                7,
                requester,
                buildJsonObject { put("isSecure", true) },
                "cooldown",
            )
        }.exceptionOrNull() as WebhookRequestException
        assertEquals(429, failure.status)
        assertEquals(now.plusSeconds(20), failure.nextAllowedAt)
        assertTrue(committed)
        coEvery { operationRepository.findByActorIdAndIdempotencyKey(3, "cooldown") } returns
            WebhookOperation(3, "cooldown", requestHash.captured, saved.captured, null, now)
        coEvery { repository.now() } returns now.plusSeconds(90)
        val replay = runCatching {
            changeWebhookSecurityModeService.execute(
                11,
                7,
                requester,
                buildJsonObject { put("isSecure", true) },
                "cooldown",
            )
        }.exceptionOrNull() as WebhookRequestException
        assertEquals(429, replay.status)
        assertEquals(failure.nextAllowedAt, replay.nextAllowedAt)
        coVerify(exactly = 0) { repository.changeMode(any(), any(), any(), any()) }
    }

    @Test
    fun `30초 경계 직전의 짧은 잔여 시간도 전환을 허용하지 않는다`() = runBlocking {
        coEvery { repository.findByIdForUpdate(7) } returns
            original.copy(modeChangedAt = now.minusSeconds(30).plusNanos(1))
        val failure = runCatching {
            changeWebhookSecurityModeService.execute(
                11,
                7,
                requester,
                buildJsonObject { put("isSecure", true) },
                "boundary",
            )
        }.exceptionOrNull()
        assertEquals(429, (failure as WebhookRequestException).status)
        coVerify(exactly = 0) { repository.changeMode(any(), any(), any(), any()) }
    }

    @Test
    fun `정확히 30초가 지나면 전환하고 다음 cooldown을 시작한다`() = runBlocking {
        val current = original.copy(modeChangedAt = now.minusSeconds(30))
        coEvery { repository.findByIdForUpdate(7) } returns current
        coEvery { repository.changeMode(current, true, any(), now) } coAnswers {
            current.copy(isSecure = true, secretHash = arg(2), modeChangedAt = now)
        }
        changeWebhookSecurityModeService.execute(
            11,
            7,
            requester,
            buildJsonObject { put("isSecure", true) },
            "allowed",
        )
        coVerify { repository.changeMode(current, true, any(), now) }
    }

    @Test
    fun `발급 후 24시간 직전까지 전환 재생은 같은 비밀키를 반환하고 다시 변경하지 않는다`() = runBlocking {
        val token = "original-secret"
        val hash = WebhookSecrets.hash("MODE:11:7:true")
        coEvery { operationRepository.findByActorIdAndIdempotencyKey(3, "retry") } returns WebhookOperation(
            3,
            "retry",
            hash,
            original.copy(isSecure = true).response(),
            secrets.encrypt(token, "3:retry:$hash"),
            now.minusSeconds(24 * 60 * 60).plusNanos(1),
        )
        val result = changeWebhookSecurityModeService.execute(
            11,
            7,
            requester,
            buildJsonObject { put("isSecure", true) },
            "retry",
        )
        assertEquals(token, result["token"].stringOrNull())
        assertEquals(urlSigner.executionPath(executionId.toString()), result["executionPath"].stringOrNull())
        assertEquals(executionId.toString(), result["executionId"].stringOrNull())
        coVerify(exactly = 0) { repository.changeMode(any(), any(), any(), any()) }
        coVerify(exactly = 2) { guard.requireSettingsManager(11, requester) }
    }

    @Test
    fun `발급 후 정확히 24시간부터 보안 모드 재시도는 비밀키 없이 기존 결과만 반환한다`() = runBlocking {
        val hash = WebhookSecrets.hash("MODE:11:7:true")
        coEvery { operationRepository.findByActorIdAndIdempotencyKey(3, "expired") } returns WebhookOperation(
            3,
            "expired",
            hash,
            original.copy(isSecure = true).response(),
            secrets.encrypt("expired-secret", "3:expired:$hash"),
            now.minusSeconds(24 * 60 * 60),
        )
        val result = changeWebhookSecurityModeService.execute(
            11,
            7,
            requester,
            buildJsonObject { put("isSecure", true) },
            "expired",
        )
        assertNull(result["token"].stringOrNull())
        assertEquals(true, result["isSecure"].booleanOrNull())
        coVerify(exactly = 0) { repository.changeMode(any(), any(), any(), any()) }
        coVerify(exactly = 2) { guard.requireSettingsManager(11, requester) }
    }

    @Test
    fun `발급 응답이 만료된 생성 요청을 반복해도 웹훅을 중복 생성하지 않는다`() = runBlocking {
        var operation: WebhookOperation? = null
        coEvery { operationRepository.findByActorIdAndIdempotencyKey(3, "create-once") } coAnswers { operation }
        coEvery { repository.create(11, 3, any(), any()) } coAnswers {
            original.copy(isSecure = true, secretHash = arg(3))
        }
        coEvery { operationRepository.save(3, "create-once", any(), any(), any()) } coAnswers {
            operation = WebhookOperation(arg(0), arg(1), arg(2), arg(3), arg(4), now)
        }
        val input = buildJsonObject {
            put("name", "bot")
            put("isSecure", true)
        }
        val first = createWebhookService.execute(11, requester, input, "create-once")
        assertNotNull(first["token"].stringOrNull())
        coEvery { repository.now() } returns now.plusSeconds(24 * 60 * 60 + 1)
        repeat(2) {
            val retry = createWebhookService.execute(11, requester, input, "create-once")
            assertNull(retry["token"].stringOrNull())
            assertEquals(
                first["id"].integerOrNull(),
                retry["id"].integerOrNull(),
            )
        }
        coVerify(exactly = 1) { repository.create(any(), any(), any(), any()) }
        coVerify(exactly = 1) { outbox.enqueue(any()) }
        coVerify(exactly = 6) { guard.requireSettingsManager(11, requester) }
    }

    @Test
    fun `실행 식별자는 생성이나 일반 수정에서 사용자가 지정할 수 없다`() = runBlocking {
        val input = buildJsonObject { put("executionId", executionId.toString()) }
        val createFailure = runCatching {
            createWebhookService.execute(11, requester, JsonObject(input + ("name" to JsonPrimitive("bot"))), "chosen")
        }
            .exceptionOrNull() as WebhookRequestException
        val patchFailure = runCatching { updateWebhookService.execute(11, 7, requester, patch(input.toString())) }
            .exceptionOrNull() as WebhookRequestException
        assertEquals(400, createFailure.status)
        assertEquals(400, patchFailure.status)
        coVerify(exactly = 0) { repository.create(any(), any(), any(), any()) }
        coVerify(exactly = 0) { repository.updateDetails(any()) }
    }

    @Test
    fun `실행 식별자가 없는 저장 응답은 재생을 거부한다`() = runBlocking {
        val hash = WebhookSecrets.hash("MODE:11:7:true")
        val oldResponse = JsonObject(original.copy(isSecure = true).response() - "executionId")
        coEvery { operationRepository.findByActorIdAndIdempotencyKey(3, "before-uuid") } returns WebhookOperation(
            3,
            "before-uuid",
            hash,
            oldResponse,
            null,
            now.minusSeconds(24 * 60 * 60),
        )
        coEvery { repository.findByIdForUpdate(7) } returns original.copy(name = "current name")
        val failure = runCatching {
            changeWebhookSecurityModeService.execute(
                11,
                7,
                requester,
                buildJsonObject { put("isSecure", true) },
                "before-uuid",
            )
        }.exceptionOrNull() as WebhookRequestException
        assertEquals(409, failure.status)
        coVerify(exactly = 0) { repository.changeMode(any(), any(), any(), any()) }
        coVerify(exactly = 0) { repository.create(any(), any(), any(), any()) }
        coVerify(exactly = 2) { guard.requireSettingsManager(11, requester) }
    }

    @Test
    fun `실행 ID가 폐기된 보안 모드 재시도는 이전 URL과 비밀키를 반환하지 않는다`() = runBlocking {
        val hash = WebhookSecrets.hash("MODE:11:7:true")
        coEvery { operationRepository.findByActorIdAndIdempotencyKey(3, "obsolete") } returns WebhookOperation(
            3,
            "obsolete",
            hash,
            original.copy(isSecure = true).response(),
            secrets.encrypt("old-secret", "3:obsolete:$hash"),
            now,
        )
        coEvery { repository.findByIdForUpdate(7) } returns original.copy(executionId = nextExecutionId)
        val failure = runCatching {
            changeWebhookSecurityModeService.execute(
                11,
                7,
                requester,
                buildJsonObject { put("isSecure", true) },
                "obsolete",
            )
        }.exceptionOrNull()
        assertEquals(409, (failure as? WebhookRequestException)?.status)
        coVerify(exactly = 0) { repository.changeMode(any(), any(), any(), any()) }
    }

    @Test
    fun `공개 웹훅 실행 ID 재발급과 같은 키 재시도는 한 번만 회전하고 숫자 ID를 유지한다`() = runBlocking {
        var current = original
        var operation: WebhookOperation? = null
        coEvery { repository.findByIdForUpdate(7) } coAnswers { current }
        coEvery { operationRepository.findByActorIdAndIdempotencyKey(3, "rotate") } coAnswers { operation }
        coEvery { repository.rotateExecutionId(7) } coAnswers {
            current.copy(executionId = nextExecutionId, updatedAt = now.plusNanos(1000)).also { current = it }
        }
        coEvery { operationRepository.save(3, "rotate", any(), any(), null) } coAnswers {
            operation = WebhookOperation(arg(0), arg(1), arg(2), arg(3), null, now)
        }
        val first = rotateWebhookExecutionIdService.execute(11, 7, requester, "rotate")
        val retry = rotateWebhookExecutionIdService.execute(11, 7, requester, "rotate")
        assertEquals(nextExecutionId.toString(), first["executionId"].stringOrNull())
        assertEquals(urlSigner.executionPath(nextExecutionId.toString()), first["executionPath"].stringOrNull())
        assertEquals(original.id, first["id"].integerOrNull())
        assertEquals(original.name, first["name"].stringOrNull())
        assertEquals(false, first["isSecure"].booleanOrNull())
        assertNull(first["token"].stringOrNull())
        assertEquals(first, retry)
        coVerify(exactly = 1) { repository.rotateExecutionId(7) }
        coVerify(exactly = 1) { outbox.enqueue(any()) }
    }

    @Test
    fun `보안 모드 cooldown 중에도 실행 ID만 재발급하고 비밀키와 모드 변경 시각을 유지한다`() = runBlocking {
        val current = original.copy(isSecure = true, secretHash = "a".repeat(64), modeChangedAt = now.minusSeconds(1))
        val updated = current.copy(executionId = nextExecutionId, updatedAt = now.plusNanos(1000))
        val event = slot<PreferenceEvent>()
        coEvery { repository.findByIdForUpdate(7) } returns current
        coEvery { repository.rotateExecutionId(7) } returns updated
        coEvery { outbox.enqueue(capture(event)) } returns Unit
        val result = rotateWebhookExecutionIdService.execute(11, 7, requester, "secure-rotate")
        assertEquals(nextExecutionId.toString(), result["executionId"].stringOrNull())
        assertEquals(true, result["isSecure"].booleanOrNull())
        assertNull(result["token"].stringOrNull())
        assertEquals(current.secretHash, event.captured.payload["secretHash"].stringOrNull())
        coVerify(exactly = 0) { repository.changeMode(any(), any(), any(), any()) }
        coVerify(exactly = 1) { repository.rotateExecutionId(7) }
    }

    @Test
    fun `다른 재발급이나 삭제로 폐기된 재발급 키는 다시 회전하지 않고 거절한다`() = runBlocking {
        val hash = WebhookSecrets.hash("ROTATE_EXECUTION_ID:11:7")
        coEvery { operationRepository.findByActorIdAndIdempotencyKey(3, "old-rotation") } returns WebhookOperation(
            3,
            "old-rotation",
            hash,
            original.response(),
            null,
            now,
        )
        for (current in listOf(original.copy(executionId = nextExecutionId), original.copy(deleted = true), null)) {
            coEvery { repository.findByIdForUpdate(7) } returns current
            val failure = runCatching {
                rotateWebhookExecutionIdService.execute(11, 7, requester, "old-rotation")
            }.exceptionOrNull()
            assertEquals(409, (failure as? WebhookRequestException)?.status)
        }
        coVerify(exactly = 0) { repository.rotateExecutionId(any()) }
        coVerify(exactly = 0) { outbox.enqueue(any()) }
    }

    @Test
    fun `생성 응답의 실행 ID가 재발급 또는 삭제되면 재시도로 새 웹훅을 만들지 않는다`() = runBlocking {
        var operation: WebhookOperation? = null
        coEvery { operationRepository.findByActorIdAndIdempotencyKey(3, "create-obsolete") } coAnswers { operation }
        coEvery { repository.create(11, 3, any(), null) } returns original
        coEvery { operationRepository.save(3, "create-obsolete", any(), any(), null) } coAnswers {
            operation = WebhookOperation(arg(0), arg(1), arg(2), arg(3), null, now)
        }
        val input = buildJsonObject { put("name", "bot") }
        createWebhookService.execute(11, requester, input, "create-obsolete")
        for (current in listOf(original.copy(executionId = nextExecutionId), original.copy(deleted = true))) {
            coEvery { repository.findByIdForUpdate(7) } returns current
            val failure = runCatching {
                createWebhookService.execute(11, requester, input, "create-obsolete")
            }.exceptionOrNull()
            assertEquals(409, (failure as? WebhookRequestException)?.status)
        }
        coVerify(exactly = 1) { repository.create(any(), any(), any(), any()) }
    }

    @Test
    fun `재발급 재시도도 현재 관리 권한을 잃었으면 저장 결과를 조회하지 않는다`() = runBlocking {
        revokeManagementPermissionOnTransactionEntry()
        val failure = runCatching {
            rotateWebhookExecutionIdService.execute(11, 7, requester, "retry")
        }.exceptionOrNull()
        assertTrue(failure is ResourceAccessDeniedException)
        coVerify(exactly = 0) { operationRepository.findByActorIdAndIdempotencyKey(any(), any()) }
        coVerify(exactly = 0) { repository.rotateExecutionId(any()) }
    }

    @Test
    fun `실행 ID 재발급은 삭제되지 않은 TEXT 채널의 웹훅에만 허용한다`() = runBlocking {
        coEvery { channels.findForUpdate(11) } returns
            ChannelLifecycleProjection(11, 2, false, now, false, "VOICE")
        val voiceFailure = runCatching {
            rotateWebhookExecutionIdService.execute(11, 7, requester, "voice")
        }.exceptionOrNull()
        assertEquals(400, (voiceFailure as? WebhookRequestException)?.status)
        coEvery { channels.findForUpdate(11) } returns
            ChannelLifecycleProjection(11, 2, true, now, false, "TEXT")
        val deletedChannel = runCatching {
            rotateWebhookExecutionIdService.execute(11, 7, requester, "deleted-channel")
        }.exceptionOrNull()
        assertEquals(404, (deletedChannel as? WebhookRequestException)?.status)
        coEvery { channels.findForUpdate(11) } returns
            ChannelLifecycleProjection(11, 2, false, now, false, "TEXT")
        coEvery { repository.findByIdForUpdate(7) } returns original.copy(deleted = true)
        val deletedWebhook = runCatching {
            rotateWebhookExecutionIdService.execute(11, 7, requester, "deleted-webhook")
        }.exceptionOrNull()
        assertEquals(404, (deletedWebhook as? WebhookRequestException)?.status)
        coVerify(exactly = 0) { repository.rotateExecutionId(any()) }
    }

    @Test
    fun `보관된 채널에서는 웹훅을 만들거나 실행 ID를 재발급하지 않는다`() = runBlocking {
        coEvery { channels.findForUpdate(11) } returns
            ChannelLifecycleProjection(11, 2, false, now, false, "TEXT", archived = true)

        val createFailure = runCatching {
            createWebhookService.execute(
                11,
                requester,
                buildJsonObject { put("name", "bot") },
                "archived-create",
            )
        }.exceptionOrNull()
        val rotateFailure = runCatching {
            rotateWebhookExecutionIdService.execute(11, 7, requester, "archived")
        }.exceptionOrNull()

        assertEquals(409, (createFailure as? WebhookRequestException)?.status)
        assertEquals(409, (rotateFailure as? WebhookRequestException)?.status)
        coVerify(exactly = 0) { repository.rotateExecutionId(any()) }
    }

    @Test
    fun `서명키가 준비되지 않으면 비밀키 암호화 설정이 있어도 조회와 변경을 허용하지 않는다`() = runBlocking {
        for (key in listOf(null, "not-base64", Base64.getEncoder().encodeToString(ByteArray(31)))) {
            configureServices(WebhookUrlSigner(key))
            val calls: List<suspend () -> Any> = listOf(
                { queryWebhooksService.execute(11, requester) },
                {
                    createWebhookService.execute(
                        11,
                        requester,
                        buildJsonObject { put("name", "bot") },
                        "create",
                    )
                },
                { updateWebhookService.execute(11, 7, requester, patch("""{"name":"changed"}""")) },
                {
                    changeWebhookSecurityModeService.execute(
                        11,
                        7,
                        requester,
                        buildJsonObject { put("isSecure", true) },
                        "mode",
                    )
                },
                { rotateWebhookExecutionIdService.execute(11, 7, requester, "rotate") },
            )
            for (call in calls) {
                val failure = runCatching { call() }.exceptionOrNull()
                assertEquals(503, (failure as? WebhookRequestException)?.status)
            }
        }
        assertFalse(committed)
        coVerify(exactly = 0) { repository.create(any(), any(), any(), any()) }
        coVerify(exactly = 0) { repository.updateDetails(any()) }
        coVerify(exactly = 0) { repository.changeMode(any(), any(), any(), any()) }
        coVerify(exactly = 0) { repository.rotateExecutionId(any()) }
        coVerify(exactly = 0) { operationRepository.findByActorIdAndIdempotencyKey(any(), any()) }
        coVerify(exactly = 0) { outbox.enqueue(any()) }
    }

    @Test
    fun `조회와 일반 수정 응답에도 같은 실행 ID의 서명 경로를 제공한다`() = runBlocking {
        coEvery { channels.findById(11) } returns ChannelLifecycleProjection(11, 2, false, now, false, "TEXT")
        coEvery { repository.findAllByChannelId(11) } returns listOf(original)
        coEvery { repository.updateDetails(original.copy(name = "changed")) } returns original.copy(name = "changed")
        val listed = queryWebhooksService.execute(11, requester).first()
        val patched = updateWebhookService.execute(11, 7, requester, patch("""{"name":"changed"}"""))
        val unchanged = updateWebhookService.execute(11, 7, requester, patch("{}"))
        for (response in listOf(listed, patched, unchanged)) {
            assertEquals(
                urlSigner.executionPath(executionId.toString()),
                response["executionPath"].stringOrNull(),
            )
            assertNull(response["token"].stringOrNull())
        }
    }

    @Test
    fun `기존 요청 재생은 서명을 저장하지 않고 현재 서명키로 경로를 발급한다`() = runBlocking {
        val hash = WebhookSecrets.hash("ROTATE_EXECUTION_ID:11:7")
        val saved = original.response()
        coEvery { operationRepository.findByActorIdAndIdempotencyKey(3, "signed-replay") } returns
            WebhookOperation(3, "signed-replay", hash, saved, null, now)
        val first = rotateWebhookExecutionIdService.execute(11, 7, requester, "signed-replay")
        val newSigner = WebhookUrlSigner(Base64.getEncoder().encodeToString(ByteArray(32) { 9 }))
        configureServices(newSigner)
        val retry = rotateWebhookExecutionIdService.execute(11, 7, requester, "signed-replay")
        assertEquals(first["executionId"].stringOrNull(), retry["executionId"].stringOrNull())
        assertNotEquals(first["executionPath"].stringOrNull(), retry["executionPath"].stringOrNull())
        assertEquals(newSigner.executionPath(executionId.toString()), retry["executionPath"].stringOrNull())
        assertNull(saved["executionPath"].stringOrNull())
        coVerify(exactly = 0) { repository.rotateExecutionId(any()) }
    }

    @Test
    fun `transaction 대기 중 권한이 회수되면 저장된 secret도 재생하지 않는다`() = runBlocking {
        revokeManagementPermissionOnTransactionEntry()
        assertTrue(
            runCatching {
                changeWebhookSecurityModeService.execute(
                    11,
                    7,
                    requester,
                    buildJsonObject { put("isSecure", true) },
                    "retry",
                )
            }.exceptionOrNull() is ResourceAccessDeniedException,
        )
        coVerify(exactly = 0) { operationRepository.findByActorIdAndIdempotencyKey(any(), any()) }
    }

    private fun revokeManagementPermissionOnTransactionEntry() {
        coEvery { transactionManager.write<JsonObject>(any()) } coAnswers {
            coEvery { guard.requireSettingsManager(11, requester) } throws ResourceAccessDeniedException("권한이 없습니다.")
            firstArg<suspend () -> JsonObject>().invoke()
        }
    }

    @Test
    fun `같은 key의 다른 요청은 409로 거부한다`() = runBlocking {
        coEvery { operationRepository.findByActorIdAndIdempotencyKey(3, "reused") } returns
            WebhookOperation(3, "reused", "different", emptyJsonObject, null, now)
        val failure = runCatching {
            changeWebhookSecurityModeService.execute(
                11,
                7,
                requester,
                buildJsonObject { put("isSecure", true) },
                "reused",
            )
        }.exceptionOrNull() as WebhookRequestException
        assertEquals(409, failure.status)
        coVerify(exactly = 0) { repository.changeMode(any(), any(), any(), any()) }
    }
}
