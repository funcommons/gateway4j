package fun.commons.gateway4j.plugin.builtins.watermark;

public class WatermarkPluginConfig {

    private boolean enabled = true;
    private String org = "企业";
    /** 主文案 SpEL 模板（支持 #{#org}、#{#header['X-User-Nick']} 等；留空则沿用默认行为）。 */
    private String textTemplate;
    /** 副文案 SpEL 模板（留空则沿用默认行为）。 */
    private String subTextTemplate;
    private String color = "rgba(200, 128, 128, 0.10)";
    private int width = 360;
    private int height = 180;
    private int fontSize = 24;
    private int rotate = -20;
    private long maxBodyLength = 1024 * 1024;
    private String scriptUrl;
    /** 会话 cookie 名，缺省对齐 DingTalkPluginConfig 的 fu-gw-token；脚本据此读 JWT payload 个性化文案。 */
    private String sessionCookieName = "fu-gw-token";
    /** 是否剥离 Content-Security-Policy 响应头；缺省 false=保留，仅在注入路径生效。 */
    private boolean stripCsp = false;

    /** 是否启用隐藏暗水印（极小字号 + 肉眼不可见微色差，机器通道增强可见）。 */
    private boolean blindEnabled = false;
    /** 暗水印文案 SpEL 模板（默认：用户ID + 服务端时间）。 */
    private String blindTemplate = "#{#header['X-User'] ?: #clientIp} #{#now}";
    /** 暗水印透明度（8-bit 有效下限 ~0.004，推荐 0.012~0.02，对应 3~5 色阶）。 */
    private double blindAlpha = 0.015;
    /** 暗水印基色（默认纯蓝 #0000ff：人眼对蓝通道最不敏感且深浅色背景均有色差）。 */
    private String blindColor = "#0000ff";
    /** 暗水印小字号（px）。 */
    private int blindFontSize = 11;
    /** 暗水印密铺单元格宽（px）。 */
    private int blindWidth = 180;
    /** 暗水印密铺单元格高（px）。 */
    private int blindHeight = 80;
    /** 暗水印旋转角度（小角度更利于 OCR 识别）。 */
    private int blindRotate = -10;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getOrg() { return org; }
    public void setOrg(String org) { this.org = org; }
    public String getTextTemplate() { return textTemplate; }
    public void setTextTemplate(String textTemplate) { this.textTemplate = textTemplate; }
    public String getSubTextTemplate() { return subTextTemplate; }
    public void setSubTextTemplate(String subTextTemplate) { this.subTextTemplate = subTextTemplate; }
    public String getColor() { return color; }
    public void setColor(String color) { this.color = color; }
    public int getWidth() { return width; }
    public void setWidth(int width) { this.width = width; }
    public int getHeight() { return height; }
    public void setHeight(int height) { this.height = height; }
    public int getFontSize() { return fontSize; }
    public void setFontSize(int fontSize) { this.fontSize = fontSize; }
    public int getRotate() { return rotate; }
    public void setRotate(int rotate) { this.rotate = rotate; }
    public long getMaxBodyLength() { return maxBodyLength; }
    public void setMaxBodyLength(long maxBodyLength) { this.maxBodyLength = maxBodyLength; }
    public String getScriptUrl() { return scriptUrl; }
    public void setScriptUrl(String scriptUrl) { this.scriptUrl = scriptUrl; }
    public String getSessionCookieName() { return sessionCookieName; }
    public void setSessionCookieName(String sessionCookieName) { this.sessionCookieName = sessionCookieName; }
    public boolean isStripCsp() { return stripCsp; }
    public void setStripCsp(boolean stripCsp) { this.stripCsp = stripCsp; }
    public boolean isBlindEnabled() { return blindEnabled; }
    public void setBlindEnabled(boolean blindEnabled) { this.blindEnabled = blindEnabled; }
    public String getBlindTemplate() { return blindTemplate; }
    public void setBlindTemplate(String blindTemplate) { this.blindTemplate = blindTemplate; }
    public double getBlindAlpha() { return blindAlpha; }
    public void setBlindAlpha(double blindAlpha) { this.blindAlpha = blindAlpha; }
    public String getBlindColor() { return blindColor; }
    public void setBlindColor(String blindColor) { this.blindColor = blindColor; }
    public int getBlindFontSize() { return blindFontSize; }
    public void setBlindFontSize(int blindFontSize) { this.blindFontSize = blindFontSize; }
    public int getBlindWidth() { return blindWidth; }
    public void setBlindWidth(int blindWidth) { this.blindWidth = blindWidth; }
    public int getBlindHeight() { return blindHeight; }
    public void setBlindHeight(int blindHeight) { this.blindHeight = blindHeight; }
    public int getBlindRotate() { return blindRotate; }
    public void setBlindRotate(int blindRotate) { this.blindRotate = blindRotate; }
}
