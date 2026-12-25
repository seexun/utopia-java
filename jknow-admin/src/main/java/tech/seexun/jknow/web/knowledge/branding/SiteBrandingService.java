package tech.seexun.jknow.web.knowledge.branding;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tech.seexun.jknow.common.AppException;

/**
 * 系统信息：全站一份的系统名称与 logo，存单行表 site_branding（迁移 V0128）。
 *
 * <p>原系统没有：名称写死在前端构建配置与词典里，logo 写死在前端资源里。这里收进库里，
 * 浏览器标签页标题、侧栏、登录页、文档页标题、标签页图标都只画库里这一份。表里恒有一行
 * （迁移种的），所以读的一侧没有「没配过」的分支。
 */
@Service
public class SiteBrandingService {

    /** 名称长度上限：侧栏 logo 旁、登录页左上角、标签页标题都要放得下。 */
    static final int NAME_MAX = 40;

    private final JdbcTemplate jdbc;

    public SiteBrandingService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 给前端的两样：名称，和带版本号的 logo 地址。 */
    public record Branding(String name, String logo) {
    }

    /** 库里的一行。 */
    record Stored(String name, byte[] logo, String mediaType, OffsetDateTime updatedAt) {
    }

    private static final String SELECT = "SELECT name, logo, media_type, updated_at FROM site_branding WHERE singleton";

    public Branding get() {
        Stored s = load();
        return new Branding(s.name(), "/api/v1/branding/logo?v=" + s.updatedAt().toInstant().toEpochMilli());
    }

    public Stored load() {
        return jdbc.queryForObject(SELECT, (rs, i) -> new Stored(
                rs.getString("name"), rs.getBytes("logo"), rs.getString("media_type"),
                rs.getObject("updated_at", OffsetDateTime.class)));
    }

    /**
     * 改名称，换 logo（没传图就沿用现在这张）。422 {@code branding_name_invalid}、
     * {@code branding_logo_too_large}、{@code branding_logo_type}、{@code branding_logo_unsafe}。
     */
    public Branding update(String name, MultipartFile logo, UUID actorId) {
        String clean = cleanName(name);
        Stored current = load();
        byte[] bytes = current.logo();
        String mediaType = current.mediaType();
        if (logo != null && !logo.isEmpty()) {
            try {
                bytes = logo.getBytes();
            } catch (IOException e) {
                throw AppException.other("could not read the uploaded logo", e);
            }
            mediaType = ImageLogos.mediaTypeOf(bytes);
        }
        jdbc.update("UPDATE site_branding SET name = ?, logo = ?, media_type = ?, "
                        + "updated_at = now(), updated_by = ? WHERE singleton",
                clean, bytes, mediaType, actorId);
        return get();
    }

    private static String cleanName(String name) {
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty() || clean.codePointCount(0, clean.length()) > NAME_MAX
                || clean.chars().anyMatch(Character::isISOControl)) {
            throw AppException.invalid("branding_name_invalid",
                    "name must be 1 to " + NAME_MAX + " characters on one line");
        }
        return clean;
    }
}
