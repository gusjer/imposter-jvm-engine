/*
 * Copyright (c) 2024.
 *
 * This file is part of Imposter.
 *
 * "Commons Clause" License Condition v1.0
 *
 * The Software is provided to you by the Licensor under the License, as
 * defined below, subject to the following condition.
 *
 * Without limiting other conditions in the License, the grant of rights
 * under the License will not include, and the License does not grant to
 * you, the right to Sell the Software.
 *
 * For purposes of the foregoing, "Sell" means practicing any or all of
 * the rights granted to you under the License to provide to third parties,
 * for a fee or other consideration (including without limitation fees for
 * hosting or consulting/support services related to the Software), a
 * product or service whose value derives, entirely or substantially, from
 * the functionality of the Software. Any license notice or attribution
 * required by the License must also include this Commons Clause License
 * Condition notice.
 *
 * Software: Imposter
 *
 * License: GNU Lesser General Public License version 3
 *
 * Licensor: Peter Cornish
 *
 * Imposter is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Imposter is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Imposter.  If not, see <https://www.gnu.org/licenses/>.
 */
package io.gatehill.imposter.plugin.soap

import io.gatehill.imposter.plugin.soap.util.SoapUtil
import io.gatehill.imposter.server.BaseVerticleTest
import io.gatehill.imposter.util.HttpUtil
import io.restassured.RestAssured
import io.vertx.core.Vertx
import io.vertx.junit5.VertxTestContext
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Tests for [SoapPluginImpl] using WSDL v1 and SOAP 1.1 where WSDLs are imported
 * using the wsdl:import element.
 */
class Wsdl1Soap11WithWsdlImportEndToEndTest : BaseVerticleTest() {
    override val pluginClass = SoapPluginImpl::class.java
    override val testConfigDirs = listOf("/wsdl1-soap11-with-wsdl-import")

    private val soapEnvNamespace = SoapUtil.soap11EnvNamespace
    private val soapContentType = SoapUtil.soap11ContentType

    @BeforeEach
    @Throws(Exception::class)
    override fun setUp(vertx: Vertx, testContext: VertxTestContext) {
        super.setUp(vertx, testContext)
        RestAssured.baseURI = "http://$host:$listenPort"
    }

    /**
     * Test operation using local types from main WSDL.
     */
    @Test
    fun testGetDataOperation() {
        val requestBody = SoapUtil.wrapInEnv(
            """
<getDataRequest xmlns="urn:com:example:main">
  <requestId>123</requestId>
</getDataRequest>
""".trim(), soapEnvNamespace
        )

        val responseBody = RestAssured.given()
            .log().ifValidationFails()
            .accept(soapContentType)
            .contentType(soapContentType)
            .header("SOAPAction", "getData")
            .body(requestBody)
            .`when`()
            .post("/main/")
            .then()
            .log().ifValidationFails()
            .statusCode(HttpUtil.HTTP_OK)
            .contentType(soapContentType)
            .body(
                allOf(
                    containsString("getDataResponse"),
                    containsString("sharedData"),
                    containsString("localField")
                )
            )
            .extract().asString()

        // Verify response contains data from imported type
        assert(responseBody.contains("123"))
        assert(responseBody.contains("Test Data"))
        assert(responseBody.contains("Local value"))
    }

    /**
     * Test operation using types from imported WSDL.
     */
    @Test
    fun testGetSharedDataOperation() {
        val requestBody = SoapUtil.wrapInEnv(
            """
<getSharedDataRequest xmlns="urn:com:example:shared">
  <dataId>456</dataId>
</getSharedDataRequest>
""".trim(), soapEnvNamespace
        )

        val responseBody = RestAssured.given()
            .log().ifValidationFails()
            .accept(soapContentType)
            .contentType(soapContentType)
            .header("SOAPAction", "getSharedData")
            .body(requestBody)
            .`when`()
            .post("/main/")
            .then()
            .log().ifValidationFails()
            .statusCode(HttpUtil.HTTP_OK)
            .contentType(soapContentType)
            .body(
                allOf(
                    containsString("getSharedDataResponse"),
                    containsString("data")
                )
            )
            .extract().asString()

        // Verify response contains shared data from imported WSDL
        assert(responseBody.contains("456"))
        assert(responseBody.contains("Shared Data"))
    }
}
