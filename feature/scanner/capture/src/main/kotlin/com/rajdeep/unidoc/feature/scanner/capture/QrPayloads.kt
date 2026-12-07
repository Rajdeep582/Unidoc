package com.rajdeep.unidoc.feature.scanner.capture

import android.net.Uri
import com.google.mlkit.vision.barcode.common.Barcode

/** Turns an ML Kit barcode into what the result sheet shows and offers. */
fun Barcode.toPayload(): QrPayload {
    val raw = rawValue.orEmpty()
    return when (valueType) {
        Barcode.TYPE_URL -> {
            val link = url?.url?.takeIf { it.isNotBlank() } ?: raw
            QrPayload(raw, QrKind.URL, title = link, detail = url?.title?.takeIf { it.isNotBlank() }, actionUri = link)
        }
        Barcode.TYPE_PHONE -> phone?.number?.takeIf { it.isNotBlank() }?.let { n ->
            QrPayload(raw, QrKind.PHONE, title = n, actionUri = "tel:${Uri.encode(n)}", phone = n)
        } ?: QrPayload(raw)
        Barcode.TYPE_EMAIL -> email?.address?.takeIf { it.isNotBlank() }?.let { a ->
            val subject = email?.subject.orEmpty()
            val body = email?.body.orEmpty()
            val query = listOfNotNull(
                subject.takeIf { it.isNotBlank() }?.let { "subject=${Uri.encode(it)}" },
                body.takeIf { it.isNotBlank() }?.let { "body=${Uri.encode(it)}" }
            ).joinToString("&")
            QrPayload(
                raw,
                QrKind.EMAIL,
                title = a,
                detail = subject.takeIf { it.isNotBlank() },
                actionUri = "mailto:$a" + if (query.isNotEmpty()) "?$query" else "",
                email = a
            )
        } ?: QrPayload(raw)
        Barcode.TYPE_SMS -> sms?.phoneNumber?.takeIf { it.isNotBlank() }?.let { n ->
            val msg = sms?.message.orEmpty()
            QrPayload(
                raw,
                QrKind.SMS,
                title = n,
                detail = msg.takeIf { it.isNotBlank() },
                actionUri = "smsto:${Uri.encode(n)}" + if (msg.isNotBlank()) "?body=${Uri.encode(msg)}" else "",
                phone = n
            )
        } ?: QrPayload(raw)
        Barcode.TYPE_WIFI -> wifi?.let { w ->
            val security = when (w.encryptionType) {
                Barcode.WiFi.TYPE_WPA -> "WPA/WPA2"
                Barcode.WiFi.TYPE_WEP -> "WEP"
                Barcode.WiFi.TYPE_OPEN -> "Open network"
                else -> null
            }
            QrPayload(
                raw,
                QrKind.WIFI,
                title = w.ssid?.takeIf {
                    it.isNotBlank()
                } ?: "Wi-Fi network",
                detail = security,
                secret = w.password
            )
        } ?: QrPayload(raw)
        Barcode.TYPE_GEO -> geoPoint?.let { g ->
            val coords = "%.6f,%.6f".format(java.util.Locale.ROOT, g.lat, g.lng)
            QrPayload(raw, QrKind.GEO, title = coords, actionUri = "geo:$coords?q=$coords")
        } ?: QrPayload(raw)
        Barcode.TYPE_CONTACT_INFO -> contactInfo?.let { c ->
            val name = c.name?.formattedName?.takeIf { it.isNotBlank() }
                ?: listOfNotNull(c.name?.first, c.name?.last).joinToString(" ").takeIf { it.isNotBlank() }
                ?: c.organization?.takeIf { it.isNotBlank() }
                ?: "Contact"
            val phoneNo = c.phones.firstOrNull()?.number?.takeIf { it.isNotBlank() }
            val mail = c.emails.firstOrNull()?.address?.takeIf { it.isNotBlank() }
            QrPayload(
                raw,
                QrKind.CONTACT,
                title = name,
                detail = listOfNotNull(phoneNo, mail, c.organization?.takeIf { it.isNotBlank() }).joinToString(" · ").ifBlank { null },
                phone = phoneNo,
                email = mail
            )
        } ?: QrPayload(raw)
        else -> QrPayload(
            raw,
            if (raw.startsWith("http://", true) ||
                raw.startsWith("https://", true)
            ) {
                QrKind.URL
            } else {
                QrKind.TEXT
            },
            actionUri = raw.takeIf { it.startsWith("http", true) }
        )
    }
}
