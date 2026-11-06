package team.acg.access.assets.approval;

import java.util.List;

public record OaApprovalForm(String requestName, List<OaField> mainFields,
                             List<List<OaField>> detailRows) {
    public record OaField(String fieldName, String fieldValue, boolean typeIsNumber) {
        public OaField {
            if (fieldName == null || fieldName.isBlank()) {
                throw new IllegalArgumentException("OA approval field name is required");
            }
            if (fieldValue == null) {
                throw new IllegalArgumentException("OA approval field value cannot be null: " + fieldName);
            }
        }
    }
}
