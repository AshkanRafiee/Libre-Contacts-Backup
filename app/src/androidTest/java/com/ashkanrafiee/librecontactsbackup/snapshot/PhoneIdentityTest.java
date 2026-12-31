package com.ashkanrafiee.librecontactsbackup.snapshot;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import static com.ashkanrafiee.librecontactsbackup.snapshot.PhoneIdentity.of;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PhoneIdentityTest {
    @Test public void unicodeDigitsAndExtensionsHaveSeparateKeys() {
        PhoneIdentity local = of("۰۲۰\u00a0۷۹۴۶-۰۰۱۸ ext. ٠٢", null, "gb");
        assertEquals("02079460018;ext=02", local.local);
        assertEquals("+442079460018;ext=02", local.international);
        assertTrue(local.equivalent(of("＋４４ 20 7946 0018x02", null, "")));
        assertTrue(local.equivalent(of("+442079460018;ext=02", null, null)));
        assertFalse(local.equivalent(of("02079460018", null, "GB")));
        assertFalse(local.equivalent(of("02079460018 x2", null, "GB")));
        assertEquals("1234", PhoneIdentity.search("+۱ ٢-３ x𝟜"));
        assertEquals("", PhoneIdentity.search(null));
    }

    @Test public void dialingPrefixesDependOnRegion() {
        PhoneIdentity uk = of("+44 20 7946 0018", null, null);
        assertTrue(uk.equivalent(of("011 44 20 7946 0018", null, "US")));
        assertTrue(uk.equivalent(of("00 44 20 7946 0018", null, "FR")));
        assertFalse(uk.equivalent(of("011442079460018", null, "")));
        assertFalse(uk.equivalent(of("02079460018", null, "invalid")));
        assertFalse(uk.equivalent(of("79460018", null, "GB")));
        assertEquals("", PhoneIdentity.country(null));
    }

    @Test public void storedAliasNeedsFullNationalNumberAndNoContradiction() {
        String uk = "+442079460018";
        PhoneIdentity local = of("02079460018", uk, "");
        assertTrue(local.equivalent(of(uk, null, "")));
        assertTrue(local.equivalent(of("020 7946 0018", null, "")));
        assertTrue(of("79460018", uk, "").conflict);
        assertTrue(of("02079460018", "+12025550112", "GB").conflict);
        PhoneIdentity conflict = of(uk, "+12025550112", "");
        assertTrue(conflict.conflict);
        assertEquals("", conflict.international);
        assertFalse(conflict.equivalent(local));
        assertFalse(conflict.equivalent(of(uk, null, "")));
        assertEquals("", of("777", "+44 1234", "").international);
    }

    @Test public void dialControlsNeverBecomeOrdinaryAliases() {
        String plain = "+12025550112";
        for (String raw : new String[]{"*123#", "#31#" + plain, plain + ",12", plain + ";12",
                plain + "p12", plain + "w12", "++12025550112", "1-800-FLOWERS"}) {
            PhoneIdentity special = of(raw, plain, "US");
            assertFalse(raw, special.ordinary);
            assertEquals(raw, special.local);
            assertEquals("", special.international);
            assertFalse(special.equivalent(of(plain, null, "US")));
            assertFalse(special.equivalent(of(PhoneIdentity.search(raw), null, "US")));
        }
        assertFalse(of(null, plain, "US").equivalent(of("", plain, "US")));
    }
}
