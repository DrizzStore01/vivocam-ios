package com.vivocam.ios

import java.io.ByteArrayOutputStream

/** Builds a Google-style Motion Photo: JPEG + XMP + MP4 appended at the end. */
object MotionPhoto {
    fun build(jpeg: ByteArray, mp4: ByteArray, presentationUs: Long): ByteArray {
        val xmp = """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="VivoCam">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
    xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
    xmlns:Container="http://ns.google.com/photos/1.0/container/"
    xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
    GCamera:MotionPhoto="1"
    GCamera:MotionPhotoVersion="1"
    GCamera:MotionPhotoPresentationTimestampUs="$presentationUs"
    GCamera:MicroVideo="1"
    GCamera:MicroVideoVersion="1"
    GCamera:MicroVideoOffset="${mp4.size}"
    GCamera:MicroVideoPresentationTimestampUs="$presentationUs">
   <Container:Directory>
    <rdf:Seq>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
     </rdf:li>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${mp4.size}" Item:Padding="0"/>
     </rdf:li>
    </rdf:Seq>
   </Container:Directory>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>""".toByteArray(Charsets.UTF_8)
        val header = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)
        val segLen = 2 + header.size + xmp.size

        // find insert point: after SOI and leading JFIF/Exif segments
        var pos = 2
        while (pos + 4 < jpeg.size && (jpeg[pos].toInt() and 0xFF) == 0xFF) {
            val m = jpeg[pos + 1].toInt() and 0xFF
            if (m != 0xE0 && m != 0xE1) break
            val len = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            if (m == 0xE1 && String(jpeg, pos + 4, minOf(20, len - 2), Charsets.ISO_8859_1).startsWith("http://ns.adobe.com")) break
            pos += 2 + len
        }
        val o = ByteArrayOutputStream(jpeg.size + mp4.size + segLen + 8)
        o.write(jpeg, 0, pos)
        o.write(0xFF); o.write(0xE1); o.write(segLen shr 8); o.write(segLen and 0xFF)
        o.write(header); o.write(xmp)
        o.write(jpeg, pos, jpeg.size - pos)
        o.write(mp4)
        return o.toByteArray()
    }
}
