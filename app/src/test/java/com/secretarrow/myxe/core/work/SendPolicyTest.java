package com.secretarrow.myxe.core.work;

import static org.junit.Assert.*;

import org.junit.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class SendPolicyTest {

    // ---- funded-destination decision ----

    @Test public void onlyAPositiveBalanceQualifiesAsDestination() {
        assertTrue(SendPolicy.hasPositiveBalance(BigInteger.ONE));
        assertTrue(SendPolicy.hasPositiveBalance(BigInteger.valueOf(1_000_000L)));
        assertFalse(SendPolicy.hasPositiveBalance(BigInteger.ZERO));               // tanpa saldo
        assertFalse(SendPolicy.hasPositiveBalance(BigInteger.ONE.negate()));       // defensive
        assertFalse(SendPolicy.hasPositiveBalance(null));                          // saldo tidak terbaca
    }

    // ---- per-sender recipient pool ----

    @Test public void poolExcludesTheSendingWalletItself() {
        List<String> pool = SendPolicy.recipientPool(
                Arrays.asList("aa", "bb", "cc"), "bb");
        assertEquals(Arrays.asList("aa", "cc"), pool);
    }

    @Test public void poolKeepsTheCandidateOrder() {
        List<String> pool = SendPolicy.recipientPool(
                Arrays.asList("cc", "aa", "bb"), "bb");
        assertEquals(Arrays.asList("cc", "aa"), pool);
    }

    @Test public void poolDropsDuplicatesAndBlankEntries() {
        List<String> pool = SendPolicy.recipientPool(
                Arrays.asList("aa", " aa", "", null, "aa", "bb"), "cc");
        assertEquals(Arrays.asList("aa", "bb"), pool);
    }

    @Test public void selfExclusionIsCaseInsensitive() {
        // the stored address is lowercase hex; the comparison must not depend on case
        // sender "aa": candidate "AA" (same wallet, different case) is excluded, "bb" stays
        assertEquals(Arrays.asList("bb"), SendPolicy.recipientPool(Arrays.asList("AA", "bb"), "aa"));
        assertEquals(Arrays.asList("bb"), SendPolicy.recipientPool(Arrays.asList("AA", "bb"), "aa".toUpperCase(java.util.Locale.ROOT)));
    }

    @Test public void poolIsNeverNullAndToleratesNullInputs() {
        assertEquals(new ArrayList<>(), SendPolicy.recipientPool(null, "aa"));
        // null sender keeps every candidate (nothing to exclude)
        assertEquals(Arrays.asList("aa"), SendPolicy.recipientPool(Arrays.asList("aa"), null));
    }

    @Test public void poolOfOneFundedWalletIsEmptyOnlyForItsOwnAddress() {
        // destination check "hanya bersaldo" left a single funded wallet:
        // only that wallet itself is skipped, everyone else can still send to it
        List<String> candidates = Arrays.asList("aa");
        assertTrue(SendPolicy.recipientPool(candidates, "aa").isEmpty());
        assertEquals(Arrays.asList("aa"), SendPolicy.recipientPool(candidates, "bb"));
    }
}
