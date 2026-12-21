package top.srcrs.domain;

/**
 * 存入用户所填写的BDUSS
 * @author srcrs
 * @Time 2020-10-31
 */
public class Cookie {
    private static final Cookie cookie = new Cookie();
    private String BDUSS;
    private String PTOKEN;
    private Cookie(){};

    public static Cookie getInstance() {
        return cookie;
    }

    public String getBDUSS() {
        return BDUSS;
    }

    public void setBDUSS(String BDUSS) {
        this.BDUSS = BDUSS;
    }

    public String getPTOKEN() {
        return PTOKEN;
    }

    public void setPTOKEN(String PTOKEN) {
        this.PTOKEN = PTOKEN;
    }

    /** 签到等移动端接口继续只带 BDUSS，保持原有行为不变 */
    public String getCookie() {
        return "BDUSS="+BDUSS;
    }

    /** 网页版 mylike 分页接口需要 BDUSS+PTOKEN 才能拿到完整关注列表 */
    public String getWebCookie() {
        if (PTOKEN == null || PTOKEN.trim().isEmpty()) {
            return "BDUSS="+BDUSS;
        }
        return "BDUSS="+BDUSS+"; PTOKEN="+PTOKEN;
    }
}
