package org.cygnusx1.eeremote.protocol

import java.io.File
import java.util.Date
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClientIdentityTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `makes a certificate a TV takes for a remote's`() {
        val certificate = ClientIdentity.create("panther/Pixel 7 (é)").certificate
        certificate.verify(certificate.publicKey)
        certificate.checkValidity(Date(1_420_070_400_000L)) // 2015, on a TV without the time
        certificate.checkValidity()
        val name = certificate.subjectX500Principal.name
        assertTrue(name, name.contains("CN=atvremote/"))
        assertTrue(name, name.contains("2.5.4.46="))
        assertEquals(certificate.subjectX500Principal, certificate.issuerX500Principal)
        assertEquals(-1, certificate.basicConstraints)
        assertEquals(listOf("1.3.6.1.5.5.7.3.2"), certificate.extendedKeyUsage)
        assertTrue(certificate.keyUsage[0] && certificate.keyUsage[2])
    }

    @Test
    fun `keeps the identity`() {
        val file = File(folder.root, "identity.p12")
        val first = ClientIdentity.load(file, "phone")
        val second = ClientIdentity.load(file, "phone")
        assertEquals(first.certificate, second.certificate)
        assertArrayEquals(first.key.encoded, second.key.encoded)
    }

    @Test
    fun `replaces a damaged file`() {
        val file = File(folder.root, "identity.p12")
        val first = ClientIdentity.load(file, "phone")
        file.writeBytes(file.readBytes().copyOf(100))
        val second = ClientIdentity.load(file, "phone")
        assertNotEquals(first.certificate, second.certificate)
        assertEquals(second.certificate, ClientIdentity.load(file, "phone").certificate)
    }
}
