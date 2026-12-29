package org.expiravo.open
import org.junit.Assert.*
import org.junit.Test
class DateRulesTest {
    private val batch=Batch(LOCAL,"1","12345678","Milk","2027-01-07","2027-01-05","Use by",2,"Chiller")
    @Test fun validDates(){assertTrue(validDate("2028-02-29"));assertFalse(validDate("2027-02-29"));assertFalse(validDate("07/01/2027"))}
    @Test fun earlyCheckReschedules(){val b=nextBatch(batch,"Checked");assertEquals("Pending",b.status);assertEquals(batch.expiry,b.checkDate);assertEquals(1,b.revision)}
    @Test fun finalCheckCompletes(){assertEquals("Checked",nextBatch(batch.copy(checkDate=batch.expiry),"Checked").status)}
    @Test fun removalCloses(){assertEquals("Removed",nextBatch(batch,"Removed").status)}
}
