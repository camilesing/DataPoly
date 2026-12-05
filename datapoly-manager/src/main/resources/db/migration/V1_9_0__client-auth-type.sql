-- 应用客户端认证算法（v1.9.0）：每个客户端行选择一种认证算法，内置 'token'（/token/generate 换取的
-- Bearer Token）为默认值且保留给宿主实现；其他取值由扩展通过
-- com.cs.common.auth.ClientAuthenticator 注册（SPI 或 Spring），管理页 /#/setting/client 的
-- 算法下拉从注册表读取。存量客户端由默认值自动回填，行为不变。
ALTER TABLE `DATAPOLY_APP_CLIENT`
    ADD COLUMN `auth_type` varchar(64) NOT NULL DEFAULT 'token' COMMENT '认证算法类型（token 为内置）' AFTER `app_secret`;