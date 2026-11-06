package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import team.acg.access.assets.auth.RequestIdentityService;

import java.util.List;

public interface OaApprovalFormMapper {
    boolean supports(String requestType);

    OaApprovalForm map(ObjectNode request, RequestIdentityService.Identity identity,
                       OaApprovalClient.OaUser oaUser, List<JsonNode> assets);
}
