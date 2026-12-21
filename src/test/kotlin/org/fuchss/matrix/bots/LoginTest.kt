package org.fuchss.matrix.bots

import de.connect2x.lognity.api.backend.Backend
import de.connect2x.lognity.backend.DefaultBackend
import de.connect2x.trixnity.clientserverapi.client.ClassicMatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.oauth2.OAuth2DeviceAuthorizationLoginFlow
import de.connect2x.trixnity.clientserverapi.client.oauth2.OAuth2MatrixClientAuthProviderData
import de.connect2x.trixnity.core.ErrorResponse
import de.connect2x.trixnity.core.MatrixServerException
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.fuchss.matrix.bots.helper.LoginMethod
import org.fuchss.matrix.bots.helper.LoginNotSupportedException
import org.fuchss.matrix.bots.helper.createAuthProviderData
import org.fuchss.matrix.bots.helper.deviceCodeMessage
import org.fuchss.matrix.bots.helper.selectLoginMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class LoginTest {
    private val authUrl = "https://auth.example.org"

    @BeforeEach
    fun setup() {
        Backend.set(DefaultBackend)
    }

    @Test
    fun selectsLoginMethodByPassword() {
        assertEquals(LoginMethod.PASSWORD, selectLoginMethod(PasswordConfig("secret")))
        assertEquals(LoginMethod.OAUTH2_DEVICE_AUTHORIZATION, selectLoginMethod(PasswordConfig("  ")))
        assertEquals(LoginMethod.OAUTH2_DEVICE_AUTHORIZATION, selectLoginMethod(PasswordConfig(null)))
        assertEquals(LoginMethod.OAUTH2_DEVICE_AUTHORIZATION, selectLoginMethod(NoPasswordConfig()))
    }

    @Test
    fun passwordLoginSucceeds() {
        val engine =
            mockServer { request ->
                when (request.route()) {
                    "POST /_matrix/client/v3/login" -> json("""{"user_id":"@bot:example.org","access_token":"token","device_id":"DEVICE"}""")
                    else -> null
                }
            }

        val authData = runBlocking { createAuthProviderData(PasswordConfig("secret"), httpClientEngine = engine) }
        assertInstanceOf(ClassicMatrixClientAuthProviderData::class.java, authData)
        assertEquals("token", (authData as ClassicMatrixClientAuthProviderData).accessToken)
    }

    @Test
    fun passwordLoginNotSupported() {
        val engine =
            mockServer { request ->
                when (request.route()) {
                    "POST /_matrix/client/v3/login" -> json("""{"errcode":"M_UNKNOWN","error":"Unknown login type"}""", HttpStatusCode.BadRequest)
                    "GET /_matrix/client/v3/login" -> json("""{"flows":[{"type":"m.login.sso"},{"type":"m.login.token"}]}""")
                    else -> null
                }
            }

        val exception =
            assertThrows(LoginNotSupportedException::class.java) {
                runBlocking { createAuthProviderData(PasswordConfig("secret"), httpClientEngine = engine) }
            }
        assertTrue(exception.message!!.contains("does not support password login"), exception.message)
        assertTrue(exception.message!!.contains("Remove `password`"), exception.message)
    }

    @Test
    fun passwordLoginWrongCredentialsKeepsOriginalError() {
        val engine =
            mockServer { request ->
                when (request.route()) {
                    "POST /_matrix/client/v3/login" -> json("""{"errcode":"M_FORBIDDEN","error":"Invalid username/password"}""", HttpStatusCode.Forbidden)
                    "GET /_matrix/client/v3/login" -> json("""{"flows":[{"type":"m.login.password"},{"type":"m.login.sso"}]}""")
                    else -> null
                }
            }

        val exception =
            assertThrows(MatrixServerException::class.java) {
                runBlocking { createAuthProviderData(PasswordConfig("wrong"), httpClientEngine = engine) }
            }
        assertEquals(HttpStatusCode.Forbidden, exception.statusCode)
        assertInstanceOf(ErrorResponse.Forbidden::class.java, exception.errorResponse)
    }

    @Test
    fun deviceLoginNotSupportedWithoutAuthMetadata() {
        val engine =
            mockServer { request ->
                when (request.route()) {
                    "GET /_matrix/client/v1/auth_metadata" -> json("""{"errcode":"M_UNRECOGNIZED","error":"Unrecognized request"}""", HttpStatusCode.NotFound)
                    else -> null
                }
            }

        val exception =
            assertThrows(LoginNotSupportedException::class.java) {
                runBlocking { createAuthProviderData(NoPasswordConfig(), httpClientEngine = engine) { error("must not be called") } }
            }
        assertTrue(exception.message!!.contains("does not support OAuth2 device login"), exception.message)
        assertTrue(exception.message!!.contains("Set `password`"), exception.message)
    }

    @Test
    fun deviceLoginNotSupportedWithoutDeviceAuthorizationEndpoint() {
        val engine =
            mockServer { request ->
                when (request.route()) {
                    "GET /_matrix/client/v1/auth_metadata" -> json(authMetadata(withDeviceAuthorization = false))
                    "POST /oauth2/registration" -> json(registrationResponse(), HttpStatusCode.Created)
                    else -> null
                }
            }

        val exception =
            assertThrows(LoginNotSupportedException::class.java) {
                runBlocking { createAuthProviderData(NoPasswordConfig(), httpClientEngine = engine) { error("must not be called") } }
            }
        assertTrue(exception.message!!.contains("Set `password`"), exception.message)
    }

    @Test
    fun deviceLoginSucceeds() {
        var tokenRequests = 0
        val engine =
            mockServer { request ->
                when (request.route()) {
                    "GET /_matrix/client/v1/auth_metadata" -> {
                        json(authMetadata(withDeviceAuthorization = true))
                    }

                    "POST /oauth2/registration" -> {
                        json(registrationResponse(), HttpStatusCode.Created)
                    }

                    "POST /oauth2/device" -> {
                        json(
                            """{"device_code":"device-code","user_code":"ABCD-EFGH","verification_uri":"$authUrl/link",""" +
                                """"verification_uri_complete":"$authUrl/link?code=ABCD-EFGH","expires_in":600,"interval":0}"""
                        )
                    }

                    "POST /oauth2/token" -> {
                        if (tokenRequests++ == 0) {
                            json("""{"error":"authorization_pending"}""", HttpStatusCode.BadRequest)
                        } else {
                            json("""{"access_token":"access","refresh_token":"refresh","token_type":"Bearer","expires_in":300}""")
                        }
                    }

                    else -> {
                        null
                    }
                }
            }

        var deviceCode: OAuth2DeviceAuthorizationLoginFlow.AuthRequestData? = null
        val authData = runBlocking { createAuthProviderData(NoPasswordConfig(), httpClientEngine = engine) { deviceCode = it } }

        assertNotNull(deviceCode)
        assertEquals("ABCD-EFGH", deviceCode!!.userCode)
        assertEquals("$authUrl/link?code=ABCD-EFGH", deviceCode.verificationUriComplete.toString())
        assertEquals(2, tokenRequests)
        assertInstanceOf(OAuth2MatrixClientAuthProviderData::class.java, authData)
        authData as OAuth2MatrixClientAuthProviderData
        assertEquals("access", authData.accessToken)
        assertEquals("refresh", authData.refreshToken)
        assertEquals("client-id", authData.clientId)
    }

    @Test
    fun deviceCodeMessageWithoutCompleteUri() {
        // MAS does not return verification_uri_complete
        val request = OAuth2DeviceAuthorizationLoginFlow.AuthRequestData("ABC123", Url("$authUrl/link"), null)
        assertEquals(
            "Login required: open $authUrl/link and enter the code ABC123 and approve the login as bot. Waiting for approval ...",
            deviceCodeMessage(NoPasswordConfig(), request)
        )
    }

    @Test
    fun deviceCodeMessageWithCompleteUri() {
        val request = OAuth2DeviceAuthorizationLoginFlow.AuthRequestData("ABC123", Url("$authUrl/link"), Url("$authUrl/link?code=ABC123"))
        assertEquals(
            "Login required: open $authUrl/link?code=ABC123 (code: ABC123) and approve the login as bot. Waiting for approval ...",
            deviceCodeMessage(NoPasswordConfig(), request)
        )
    }

    private fun authMetadata(withDeviceAuthorization: Boolean): String {
        val deviceAuthorization = if (withDeviceAuthorization) ""","device_authorization_endpoint":"$authUrl/oauth2/device"""" else ""
        return """{"issuer":"$authUrl/","authorization_endpoint":"$authUrl/authorize","token_endpoint":"$authUrl/oauth2/token",""" +
            """"registration_endpoint":"$authUrl/oauth2/registration","revocation_endpoint":"$authUrl/oauth2/revoke",""" +
            """"code_challenge_methods_supported":["S256"],"response_modes_supported":["query","fragment"],"response_types_supported":["code"],""" +
            """"grant_types_supported":["authorization_code","refresh_token","urn:ietf:params:oauth:grant-type:device_code"]$deviceAuthorization}"""
    }

    private fun registrationResponse() =
        """{"client_id":"client-id","application_type":"native","client_uri":"https://github.com/dfuchss/matrix-bot-base",""" +
            """"redirect_uris":["http://localhost/"],"grant_types":["urn:ietf:params:oauth:grant-type:device_code","refresh_token"],""" +
            """"token_endpoint_auth_method":"none"}"""

    private fun HttpRequestData.route() = "${method.value} ${url.encodedPath}"

    private class Response(
        val body: String,
        val status: HttpStatusCode
    )

    private fun json(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK
    ) = Response(body, status)

    private fun mockServer(handler: (HttpRequestData) -> Response?) =
        MockEngine { request ->
            val response = handler(request) ?: Response("""{"errcode":"M_UNRECOGNIZED","error":"Unrecognized request"}""", HttpStatusCode.NotFound)
            respondJson(response)
        }

    private fun MockRequestHandleScope.respondJson(response: Response): HttpResponseData =
        respond(response.body, response.status, headersOf(HttpHeaders.ContentType, "application/json"))

    private class PasswordConfig(
        override val password: String?
    ) : TestConfig()

    private class NoPasswordConfig : TestConfig()

    private abstract class TestConfig : IConfig {
        override val prefix = "bot"
        override val baseUrl = "https://matrix.example.org"
        override val username = "bot"
        override val dataDirectory = "./target/login-test"
        override val admins = listOf("@admin:example.org")
        override val users = listOf<String>()
    }
}
