-- V0115__drop_open_registration_column：删 deployment_settings.open_registration 列。
--
-- 注册开关只由若依参数 sys.account.registerUser 管（SysRegisterController 读它）——
-- 部署页这个开关是死的，还和实际注册行为打架（sys 问题 8a）。GET/PUT
-- /api/v1/admin/deployment 已不再收发该键、DeploymentSettingsMapper.selectOpenRegistration
-- 已删，列本体在此移除。

ALTER TABLE deployment_settings DROP COLUMN open_registration;
