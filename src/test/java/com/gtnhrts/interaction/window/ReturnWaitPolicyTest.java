package com.gtnhrts.interaction.window;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReturnWaitPolicyTest {
    @Test void onlyExternalOpensCanUseAnUnrelatedEcho() {
        for (boolean local : new boolean[]{true, false}) {
            int strict = local ? 3 : 10;
            int external = local ? 1 : 3;
            for (int age = -1; age <= 20; age++) {
                assertEquals(age >= 0 && age < external, ReturnWaitPolicy.waiting(age, local, true, false));
                assertFalse(ReturnWaitPolicy.waiting(age, local, true, true));
                for (boolean echo : new boolean[]{true, false})
                    assertEquals(age >= 0 && age < strict, ReturnWaitPolicy.waiting(age, local, false, echo));
            }
        }
    }
}
