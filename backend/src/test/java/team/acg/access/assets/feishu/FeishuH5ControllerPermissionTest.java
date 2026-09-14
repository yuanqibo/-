package team.acg.access.assets.feishu;

import com.idanchuang.ecp.sdk.spring.annotation.RequirePermission;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FeishuH5ControllerPermissionTest {
    @Test
    void limitsSignatureRequestsToUsersWhoCanViewAssets() throws Exception {
        RequirePermission permission = FeishuH5Controller.class.getMethod("h5Config", String.class)
            .getAnnotation(RequirePermission.class);

        assertThat(permission).isNotNull();
        assertThat(permission.permissions()).containsExactly("asset:item:view");
    }
}
