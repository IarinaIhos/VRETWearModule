package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.HrvMetrics
import com.iarinaihos.vret.domain.analysis.MalikFilter
import com.iarinaihos.vret.domain.analysis.RrSeries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The artefact rule and, more importantly, what happens to the successive-difference measures
 * once it has punched a hole in the series.
 */
class MalikFilterTest {

    @Test
    fun `a steady rhythm is left completely alone`() {
        val steady = listOf(900, 910, 895, 905, 900, 898, 902)

        val filtered = MalikFilter.apply(steady)

        assertEquals(0, filtered.rejected)
        assertEquals(steady, filtered.series.intervals)
        assertEquals("no gaps means one segment", 1, filtered.series.segments.size)
    }

    @Test
    fun `a missed beat is rejected even though it passes the absolute bounds`() {
        // 1840 ms is two beats read as one. It sits well inside 300-2000 ms, which is why the
        // absolute filter cannot see it.
        val withMiss = listOf(900, 910, 1840, 905, 900, 898)

        val filtered = MalikFilter.apply(withMiss)

        assertEquals(1, filtered.rejected)
        assertTrue(1840 !in filtered.series.intervals)
    }

    @Test
    fun `an extra beat is rejected even though it passes the absolute bounds`() {
        // 460 ms is one beat split in two.
        val withExtra = listOf(900, 910, 460, 905, 900, 898)

        val filtered = MalikFilter.apply(withExtra)

        assertEquals(1, filtered.rejected)
        assertTrue(460 !in filtered.series.intervals)
    }

    @Test
    fun `rejection splits the series rather than closing the gap silently`() {
        val withMiss = listOf(900, 910, 1840, 905, 900, 898)

        val filtered = MalikFilter.apply(withMiss)

        assertEquals(2, filtered.series.segments.size)
        assertEquals(listOf(900, 910), filtered.series.segments[0])
        assertEquals(listOf(905, 900, 898), filtered.series.segments[1])
    }

    @Test
    fun `nothing is interpolated in place of a rejected interval`() {
        val withMiss = listOf(900, 910, 1840, 905, 900, 898)

        val filtered = MalikFilter.apply(withMiss)

        assertEquals(
            "the survivor count must fall by exactly the rejection count",
            withMiss.size - 1,
            filtered.series.size
        )
    }

    // ---------- the gap must not become a difference ----------

    @Test
    fun `successive differences never straddle a removed beat`() {
        // 910 and 905 were not adjacent - a beat sat between them. Treating them as adjacent
        // would measure the removal rather than the rhythm.
        val series = RrSeries(listOf(listOf(900, 910), listOf(905, 900, 898)))

        // Differences within segments: (910-900)=10, (900-905)=-5, (898-900)=-2.
        // squares 100, 25, 4 -> mean 43 -> sqrt = 6.5574...
        assertEquals(6.557438524, HrvMetrics.rmssd(series), 1e-6)
    }

    @Test
    fun `the gap-blind form would have produced a different answer`() {
        // Guards the test above from passing trivially: flattening the same series and taking
        // naive successive differences includes the (905 - 910) step across the hole.
        val series = RrSeries(listOf(listOf(900, 910), listOf(905, 900, 898)))

        val gapAware = HrvMetrics.rmssd(series)
        val gapBlind = HrvMetrics.rmssd(series.intervals)

        assertTrue(
            "the two must differ, or this test proves nothing",
            kotlin.math.abs(gapAware - gapBlind) > 0.1
        )
    }

    @Test
    fun `a lone survivor between two rejections contributes no difference`() {
        // Segment of one has no successive pair inside it, so it adds nothing to RMSSD - but it
        // still counts towards SDNN and the mean.
        val series = RrSeries(listOf(listOf(900, 910), listOf(870), listOf(905, 900)))

        val diffsOnly = HrvMetrics.rmssd(series)
        // (910-900)=10 and (900-905)=-5 -> squares 100, 25 -> mean 62.5 -> 7.9057
        assertEquals(7.905694150, diffsOnly, 1e-6)
        assertEquals(5, series.size)
    }

    @Test
    fun `pnn50 is also gap aware`() {
        val series = RrSeries(listOf(listOf(900, 910), listOf(905, 900, 898)))

        // Of the three within-segment differences (10, -5, -2), none exceeds 50 ms.
        assertEquals(0.0, HrvMetrics.pnn50(series), 1e-9)
    }

    // ---------- the corruption this was built for ----------

    @Test
    fun `a single rogue interval no longer dominates rmssd`() {
        val clean = listOf(900, 910, 895, 905, 900, 898, 902, 906)
        val corrupted = clean.toMutableList().also { it[4] = 1800 }

        val before = HrvMetrics.rmssd(corrupted)
        val after = HrvMetrics.rmssd(MalikFilter.apply(corrupted).series)

        assertTrue("one rogue interval should wreck the unfiltered figure", before > 300.0)
        assertTrue("and the filtered figure should look like the clean rhythm", after < 20.0)
    }

    @Test
    fun `a series too short for a neighbourhood is passed through untouched`() {
        val tiny = listOf(900, 1800)

        val filtered = MalikFilter.apply(tiny)

        assertEquals(0, filtered.rejected)
        assertEquals(tiny, filtered.series.intervals)
    }

    @Test
    fun `the median is used rather than the mean`() {
        // With neighbours 850, 860, 2000, 870 the mean is 1145 and the outlier under test at
        // 865 would look wrong against it. Against the median of 865 it is plainly fine.
        val values = listOf(850, 860, 865, 2000, 870, 855, 862)

        val filtered = MalikFilter.apply(values)

        assertTrue("the genuine interval must survive", 865 in filtered.series.intervals)
        assertTrue("the outlier must not", 2000 !in filtered.series.intervals)
    }
}
