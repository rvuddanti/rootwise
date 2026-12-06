package dev.rootwise.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class DemoStateTest {

    private final DemoState state = new DemoState(new DemoProperties("payment", "2.3.0", "t", "http://%s:8080"));

    @Test
    void deployReturnsPreviousVersion() {
        assertThat(state.deploy("2.3.1")).isEqualTo("2.3.0");
        assertThat(state.version()).isEqualTo("2.3.1");
    }

    @Test
    void connectionLeakIsCappedAtPoolSizeAndRestartClearsIt() {
        state.setFault("pool-leak", true);
        for (int i = 0; i < 25; i++) {
            state.leakConnection();
        }
        assertThat(state.leakConnection()).isEqualTo(DemoState.POOL_SIZE);
        state.restart();
        assertThat(state.fault("pool-leak")).isFalse();
        assertThat(state.leakConnection()).isEqualTo(1);
    }

    @Test
    void rejectsUnknownFaultsAndFlags() {
        assertThatThrownBy(() -> state.setFault("rm-rf", true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> state.setFlag("everything", true)).isInstanceOf(IllegalArgumentException.class);
    }
}
