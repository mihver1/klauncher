package dev.klauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmartTargetTest {
    @Test fun webAddsOnlyTheMissingSchemeAndPreservesRawComponents() {
        val links = listOf(
            "example.com", "www.example.co.uk/a/B?x=1&y=a+b#Two",
            "Ex-ample.test:8443/@User/%2f%20?q=Иван%2B1&next=https://other.test/",
            "пример.рф/путь?тег=лето#день", "xn--e1afmkfd.xn--p1ai/",
        )
        for (link in links) {
            assertEquals(link, SmartTarget(TargetKind.WEB, "https://$link"), smartTarget(link))
        }
        val explicit = listOf("http://example.com?q=a@b.com", "https://пример.рф:65535/тест",
            "http://localhost:8080", "http://192.168.1.1/", "https://[::1]:443/")
        for (link in explicit) assertEquals(link, SmartTarget(TargetKind.WEB, link), smartTarget(link))
        assertEquals(SmartTarget(TargetKind.WEB, "http://Site.org/A"), smartTarget("HTTP://Site.org/A"))
    }

    @Test fun webRequiresAnUnambiguousAuthorityAndValidEscapes() {
        reject(
            "javascript:alert(1)", "intent://example.com", "ftp://example.com", "file:///example.com",
            "data:text/html,example.com", "//example.com", "http://", "https:///example.com",
            "https://user:pass@example.com/", "http://user@пример.рф/", "example.com%40evil.test",
            "https://good.test\\@evil.test/", "http://-bad.test", "bad-.test", "bad_host.test",
            ".example.com", "a..test", "example.com.", "example.x", "example.123", "xn--a.test",
            "${"a".repeat(64)}.org", "http://999.2.3.4", "192.168.1.1", "localhost:8080",
            "http://010.0.0.1/", "https://[::1]:", "ex\u034fample.org", "example.ⓒⓞⓜ",
            "example.org:", "example.org:0", "example.org:+80", "example.org:12a", "пример.рф:65536",
            "http://example.org:9999999999", "example.com/%2", "example.com/%GG",
            "example.com/%0d%0Abcc", "example.com/${"a".repeat(2048)}",
        )
    }

    @Test fun addressesAreSingleAndNeverContainMailHeaders() {
        for (mail in listOf("Jane.Doe+news@sub.Example.com", "a_b-c@пример.рф", "иван@пример.рф")) {
            assertEquals(mail, SmartTarget(TargetKind.EMAIL, mail), smartTarget(mail))
        }
        reject(
            "mailto:me@example.com", "me@example.com?subject=Hi", "me@example.com#fragment",
            "me@example.com%0aBcc:foo@test.com", "me%0D%0ABcc@example.com", "me?bcc@example.com",
            "me@example.com,other@example.com", "me@example.com;other@example.com", "A <a@b.co>",
            "a@@example.com", "a@example.com:8080", "@example.com", "me@localhost", "a@bad..org",
            ".first@example.com", "last.@example.com", "a..b@example.com", "${"a".repeat(65)}@b.co",
        )
    }

    @Test fun invisibleCharactersAndEmbeddedWhitespaceDoNotJoinTargets() {
        for (bad in listOf("\n", "\r", "\t", "\u0000", "\u00a0", "\u200b", "\u202e", "\ufeff")) {
            reject("https://ex${bad}ample.com", "https://example.com/path$bad",
                "${bad}me@example.com", "a@ex${bad}ample.com", "123${bad}4567")
        }
        reject("open example.com", "example.com/a b", "a b@example.com", "a@b.co hello")
    }

    @Test fun phonesKeepOnlyTheLeadingPlusAndDigits() {
        val numbers = mapOf(
            "+7 (999) 123-45-67" to "+79991234567", "8(800)555-35-35" to "88005553535",
            "8-800-555-35-35" to "88005553535", "+1 (415) 555-0123" to "+14155550123",
            "+44 20 7946 0958" to "+442079460958", "+1 555 0123" to "+15550123",
            "123-45-67" to "1234567", "555-0123" to "5550123", "415-555-0123" to "4155550123",
            "1234567" to "1234567", "+123456789012345" to "+123456789012345",
        )
        for ((text, number) in numbers) assertEquals(text, SmartTarget(TargetKind.PHONE, number), smartTarget(text))
    }

    @Test fun mathDatesAppsAndMalformedNumbersAreNotTargets() {
        reject(
            "", "   ", "Telegram", "2GIS", "7-Zip", "1Password", "call 89991234567",
            "123456", "+1234567890123456", "112", "tel:+79991234567", "*1234567#",
            "1234567;1", "1234567,12", "++79991234567", "8 (999 123-45-67", "12345)678",
            "1234567-", "123--4567", "1234567+8", "1234567-8", "1234-5678", "1234 - 5678",
            "1000000/2", "2*(1234567)", "123.4567", "1.2.3", "2026-01-31", "31.01.2026",
            "01/31/2026", "20260131", "31 01 2026", "1 12 2026",
        )
    }

    private fun reject(vararg inputs: String) {
        for (text in inputs) assertNull(text, smartTarget(text))
    }
}
