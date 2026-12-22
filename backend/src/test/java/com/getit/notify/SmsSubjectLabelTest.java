package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SmsSubjectLabelTest {

    @Test
    void labelsByReferencedEntity() {
        assertThat(SmsSubjectLabel.prefix("PURCHASE_DONE", 1L)).contains("[주문 #1] ");
        assertThat(SmsSubjectLabel.prefix("SETTLEMENT_PAID", 8L)).contains("[주문 #8] ");
        assertThat(SmsSubjectLabel.prefix("DISPUTE_OPENED", 2L)).contains("[분쟁 #2] ");
        assertThat(SmsSubjectLabel.prefix("AUTO_PURCHASE_COMPENSATED", 3L)).contains("[자동구매 #3] ");
        assertThat(SmsSubjectLabel.prefix("PURCHASE_ABANDONED", 4L)).contains("[매물 #4] ");
        assertThat(SmsSubjectLabel.prefix("PURCHASE_COMPENSATED", 5L)).contains("[매물 #5] ");
        assertThat(SmsSubjectLabel.prefix("LINKED_ACCOUNT_VERIFIED", 5L)).isEmpty();
    }

    @Test
    void unknownTypeOrNullRefIdHasNoLabel() {
        assertThat(SmsSubjectLabel.prefix("NO_SUCH_TYPE", 1L)).isEmpty();
        assertThat(SmsSubjectLabel.prefix("PURCHASE_DONE", null)).isEmpty();
    }
}
