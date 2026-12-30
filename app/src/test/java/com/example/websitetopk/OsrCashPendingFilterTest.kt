package com.example.websitetopk

import org.junit.Assert.*
import org.junit.Test

class OsrCashPendingFilterTest {
    @Test fun serverAuthoritativePredicateWinsEvenWhenLegacyFallbackDiffers() {
        assertFalse(OsrCashPendingFilter.matches(false,1,"Supplier",100.0,10.0))
        assertTrue(OsrCashPendingFilter.matches(true,0,"No",0.0,50.0))
    }
    @Test fun excludesUndeliveredNoNilAndBlankSuppliers() {
        for(supplier in listOf("No"," no ","NIL"," Nil "," ","")){
            assertFalse(OsrCashPendingFilter.matches(null,1,supplier,100.0,50.0))
        }
        assertFalse(OsrCashPendingFilter.matches(null,0,"Supplier",100.0,50.0))
        // Web template compares raw JSON value with numeric 1; string "1" is pending.
        assertFalse(OsrCashPendingFilter.matches(null,"1","Supplier",100.0,50.0))
        assertTrue(OsrCashPendingFilter.matches(null,true,"Supplier",100.0,50.0))
        assertTrue(OsrCashPendingFilter.matches(null,1.0,"Supplier",100.0,50.0))
    }
    @Test fun excludesNonPositiveSellAndFullOrOverpaid() {
        assertTrue(OsrCashPendingFilter.matches(null,1,"Supplier",100.0,30.0))
        assertFalse(OsrCashPendingFilter.matches(null,1,"Supplier",0.0,-4.0))
        assertFalse(OsrCashPendingFilter.matches(null,1,"Supplier",-2.0,-4.0))
        assertFalse(OsrCashPendingFilter.matches(null,1,"Supplier",100.0,100.0))
        assertFalse(OsrCashPendingFilter.matches(null,1,"Supplier",100.0,101.0))
    }
    @Test fun websiteUsesRoundedDisplayValuesForTapFilter() {
        assertFalse(OsrCashPendingFilter.matches(null,1,"Supplier",10.004,10.002))
        assertTrue(OsrCashPendingFilter.matches(null,1,"Supplier",0.006,0.0))
        // Exact tie (0.125) rounds to 0.12, not Java Formatter's 0.13.
        assertFalse(OsrCashPendingFilter.matches(null,1,"Supplier",0.125,0.12))
        // Python binary 2.675 formats as 2.67; avoid decimal-string rounding.
        assertFalse(OsrCashPendingFilter.matches(null,1,"Supplier",2.675,2.67))
        assertFalse(OsrCashPendingFilter.matches(null,1,"Supplier",Double.NaN,0.0))
    }
}
