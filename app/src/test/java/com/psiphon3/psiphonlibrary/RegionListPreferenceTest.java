package com.psiphon3.psiphonlibrary;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;

public class RegionListPreferenceTest {
    @Test
    public void beforeFirstConnectionOnlyBestPerformanceIsAvailable() {
        assertEquals(Collections.singletonList(PsiphonConstants.REGION_CODE_ANY),
                RegionListPreference.selectableRegionCodes(""));
    }

    @Test
    public void keepsCoreOrderWithoutUnknownRegionsOrDuplicateChoices() {
        assertEquals(Arrays.asList(PsiphonConstants.REGION_CODE_ANY, "SE", "CA", "GB"),
                RegionListPreference.selectableRegionCodes("SE,,CA,ZZ,SE,GB"));
    }
}
