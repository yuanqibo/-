package team.acg.access.assets.feishu;

import com.idanchuang.ecp.sdk.spring.annotation.RequirePermission;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/integrations/feishu")
public class FeishuH5Controller {
    private final FeishuH5SignatureService signatureService;

    public FeishuH5Controller(FeishuH5SignatureService signatureService) {
        this.signatureService = signatureService;
    }

    @GetMapping("/h5-config")
    @RequirePermission(permissions = "asset:item:view")
    public FeishuH5SignatureService.H5Config h5Config(@RequestParam String url) {
        return signatureService.signForPage(url);
    }
}
