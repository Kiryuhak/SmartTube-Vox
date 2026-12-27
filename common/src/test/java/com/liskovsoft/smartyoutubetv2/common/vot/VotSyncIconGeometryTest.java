package com.liskovsoft.smartyoutubetv2.common.vot;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;

import javax.xml.parsers.DocumentBuilderFactory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies symmetric circular geometry and non-distorted ImageView scaling for ic_vot_sync.
 */
public class VotSyncIconGeometryTest {

    private static File resolveCommonRes(String relPath) {
        File direct = new File("src/main/res/" + relPath);
        if (direct.exists()) {
            return direct;
        }
        return new File("common/src/main/res/" + relPath);
    }

    @Test
    public void syncVectorHasSquareViewportAndSymmetricCircularArcs() throws Exception {
        File xml = resolveCommonRes("drawable/ic_vot_sync.xml");
        assertTrue("Missing ic_vot_sync.xml at " + xml.getAbsolutePath(), xml.exists());
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml);
        Element vector = doc.getDocumentElement();
        assertEquals("24dp", vector.getAttribute("android:width"));
        assertEquals("24dp", vector.getAttribute("android:height"));
        assertEquals("24", vector.getAttribute("android:viewportWidth"));
        assertEquals("24", vector.getAttribute("android:viewportHeight"));

        NodeList paths = vector.getElementsByTagName("path");
        assertEquals(2, paths.getLength());
        String arrowPath = ((Element) paths.item(1)).getAttribute("android:pathData");
        assertTrue("Expected circular outer arc A5.5,5.5", arrowPath.contains("A5.5,5.5"));
        assertTrue("Expected circular inner arc A4.0,4.0", arrowPath.contains("A4.0,4.0"));
        assertTrue("Expected symmetric top/bottom tips", arrowPath.contains("14.5,7.25") && arrowPath.contains("9.5,16.75"));
    }

    @Test
    public void overlayIconUsesFitCenterAndSquareSize() throws Exception {
        File layout = resolveCommonRes("layout/vot_progress_overlay.xml");
        assertTrue("Missing vot_progress_overlay.xml", layout.exists());
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(layout);
        NodeList images = doc.getElementsByTagName("ImageView");
        Element progressIcon = null;
        for (int i = 0; i < images.getLength(); i++) {
            Element el = (Element) images.item(i);
            if ("@+id/vot_progress_icon".equals(el.getAttribute("android:id"))) {
                progressIcon = el;
                break;
            }
        }
        assertNotNull("vot_progress_icon not found", progressIcon);
        assertEquals("fitCenter", progressIcon.getAttribute("android:scaleType"));
        assertEquals("@dimen/vot_overlay_icon_size", progressIcon.getAttribute("android:layout_width"));
        assertEquals("@dimen/vot_overlay_icon_size", progressIcon.getAttribute("android:layout_height"));
    }
}
