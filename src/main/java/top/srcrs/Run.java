package top.srcrs;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.apache.http.HttpEntity;
import org.apache.http.HttpResponse;
import org.apache.http.client.HttpClient;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.util.EntityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.srcrs.domain.Cookie;
import top.srcrs.util.Encryption;
import top.srcrs.util.Request;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * 程序运行开始的地方
 *
 * @author srcrs
 * @Time 2020-10-31
 */
public class Run {
    /**
     * 获取日志记录器对象
     */
    private static final Logger LOGGER = LoggerFactory.getLogger(Run.class);

    /**
     * 获取用户所有关注贴吧
     */
    String LIKE_URL = "https://tieba.baidu.com/mo/q/newmoindex";
    /**
     * 获取用户的tbs
     */
    String TBS_URL = "http://tieba.baidu.com/dc/common/tbs";
    /**
     * 贴吧签到接口
     */
    String SIGN_URL = "http://c.tieba.baidu.com/c/c/forum/sign";
    /**
     * 网页版 mylike 页面中关注吧名的匹配规则（吧名在 title 属性里）
     */
    private static final java.util.regex.Pattern MYLIKE_TITLE_PATTERN =
            java.util.regex.Pattern.compile("<a href=\"/f\\?kw=[^\"]+\" title=\"([^\"]+)\">");

    /**
     * 存储用户所关注的贴吧
     */
    private List<String> follow = new ArrayList<>();
    /**
     * 签到成功的贴吧列表
     */
    private static List<String> success = new ArrayList<>();

    /**
     * 签到失败的贴吧列表
     */
    private static HashSet<String> failed = new HashSet<String>();

    /**
     * 失效的贴吧列表
     */
    private static List<String> invalid = new ArrayList<>();

    /**
     * 用户的tbs
     */
    private String tbs = "";
    /**
     * 用户所关注的贴吧数量
     */
    private static Integer followNum = 201;

    public static void main(String[] args) {
        Cookie cookie = Cookie.getInstance();
        // 存入Cookie，以备使用
        if (args.length == 0) {
            LOGGER.warn("请在Secrets中填写BDUSS");
        }
        cookie.setBDUSS(args[0]);
        // PTOKEN 通过环境变量传入，用于补全老接口拿不到的新关注吧（可选，缺省时退回原逻辑）
        String ptoken = System.getenv("PTOKEN");
        if (ptoken != null && !ptoken.trim().isEmpty()) {
            cookie.setPTOKEN(ptoken.trim());
        } else {
            LOGGER.warn("未配置 PTOKEN，将只用老接口获取关注列表（新关注的吧可能漏签）");
        }
        Run run = new Run();
        run.getTbs();
        run.getFollow();
        run.runSign();
        LOGGER.info("共 {} 个贴吧 - 成功: {} - 失败: {} - {} ", followNum, success.size(), followNum - success.size(), failed);
        LOGGER.info("失效 {} 个贴吧: {} ", invalid.size(), invalid);
        if (args.length == 2) {
            run.send(args[1]);
        }
    }

    /**
     * 进行登录，获得 tbs ，签到的时候需要用到这个参数
     *
     * @author srcrs
     * @Time 2020-10-31
     */
    public void getTbs() {
        try {
            JSONObject jsonObject = Request.get(TBS_URL);
            if ("1".equals(jsonObject.getString("is_login"))) {
                LOGGER.info("获取tbs成功");
                tbs = jsonObject.getString("tbs");
            } else {
                LOGGER.warn("获取tbs失败 -- " + jsonObject);
            }
        } catch (Exception e) {
            LOGGER.error("获取tbs部分出现错误 -- " + e);
        }
    }

    /**
     * 获取用户所关注的贴吧列表
     *
     * @author srcrs
     * @Time 2020-10-31
     */
    public void getFollow() {
        try {
            JSONObject jsonObject = Request.get(LIKE_URL);
            LOGGER.info("获取贴吧列表成功");
            JSONArray jsonArray = jsonObject.getJSONObject("data").getJSONArray("like_forum");
            followNum = jsonArray.size();
            // 获取用户所有关注的贴吧
            for (Object array : jsonArray) {
                String tiebaName = ((JSONObject) array).getString("forum_name");
                if ("0".equals(((JSONObject) array).getString("is_sign"))) {
                    // 将为签到的贴吧加入到 follow 中，待签到
                    follow.add(tiebaName.replace("+", "%2B"));
                    // 过滤失效的贴吧
                    if (Request.isTiebaNotExist(tiebaName)) {
                        follow.remove(tiebaName);
                        invalid.add(tiebaName);
                        failed.add(tiebaName);
                    }
                } else {
                    // 将已经成功签到的贴吧，加入到 success
                    success.add(tiebaName);
                }
            }
        } catch (Exception e) {
            LOGGER.error("获取贴吧列表部分出现错误 -- " + e);
        }
        // 老接口最多只返回约 200 个吧，新关注的吧会被漏掉。
        // 用网页分页接口补全，合并时去重、且不影响已判定为“已签/失效”的吧。
        supplementFollowFromMylike();
    }

    /**
     * 用网页版“我关注的吧”分页接口补全关注列表。
     * 老接口 newmoindex 最多返回约 196~200 个吧，新关注的吧排在后面拿不到。
     * 分页接口 f/like/mylike?pn=N 每页约 20 个，可拉全所有关注的吧。
     * 只把“老接口里完全没有、且未签、未失效”的吧补进 follow，并同步增加 followNum。
     */
    private void supplementFollowFromMylike() {
        Cookie cookie = Cookie.getInstance();
        if (cookie.getPTOKEN() == null || cookie.getPTOKEN().trim().isEmpty()) {
            return;
        }
        try {
            // 老接口已见过的吧（无论已签还是待签），不再重复处理
            Set<String> known = new HashSet<>();
            for (String name : success) {
                known.add(name.replace("%2B", "+"));
            }
            for (String name : follow) {
                known.add(name.replace("%2B", "+"));
            }
            for (String name : invalid) {
                known.add(name.replace("%2B", "+"));
            }

            int added = 0;
            // 连续两页解析不到吧名即认为到末尾；最多翻 20 页兜底
            int emptyPages = 0;
            for (int pn = 1; pn <= 20; pn++) {
                String html = Request.getMylikePage(pn);
                if (html == null || html.isEmpty()) {
                    break;
                }
                // mylike 页面结构：<a href="/f?kw=..." title="吧名">吧名</a>
                java.util.regex.Matcher m = MYLIKE_TITLE_PATTERN.matcher(html);
                int pageFound = 0;
                while (m.find()) {
                    pageFound++;
                    String name = m.group(1).trim();
                    if (name.isEmpty() || known.contains(name)) {
                        continue;
                    }
                    known.add(name);
                    String key = name.replace("+", "%2B");
                    // 分页接口能返回即说明该吧存在，无需再做失效检查（也省去额外请求风控）
                    follow.add(key);
                    added++;
                    LOGGER.info("补全新关注的吧: {}", name);
                }
                // 注意：不能用“有没有新增”判断是否到末尾——老接口已签的吧都在 known 里，
                // 前面多页可能全是重复。只有“整页解析不到任何吧名”才是真的到末尾。
                if (pageFound == 0) {
                    emptyPages++;
                    if (emptyPages >= 2) {
                        break;
                    }
                } else {
                    emptyPages = 0;
                }
            }
            if (added > 0) {
                followNum = followNum + added;
                LOGGER.info("分页接口补全 {} 个新关注的吧，签到总数调整为 {}", added, followNum);
            }
        } catch (Exception e) {
            LOGGER.warn("分页补全失败（不影响原有签到） -- {}", e);
        }
    }

    /**
     * 开始进行签到，每一轮性将所有未签到的贴吧进行签到，一共进行5轮，如果还未签到完就立即结束
     * 一般一次只会有少数的贴吧未能完成签到，为了减少接口访问次数，每一轮签到完等待1分钟，如果在过程中所有贴吧签到完则结束。
     *
     * @author srcrs
     * @Time 2020-10-31
     */
    public void runSign() {
        // 当执行 5 轮所有贴吧还未签到成功就结束操作
        Integer flag = 5;
        try {
            while (success.size() < followNum && flag > 0) {
                LOGGER.info("-----第 {} 轮签到开始-----", 5 - flag + 1);
                LOGGER.info("还剩 {} 贴吧需要签到", followNum - success.size());
                Iterator<String> iterator = follow.iterator();
                while (iterator.hasNext()) {
                    String s = iterator.next();
                    String rotation = s.replace("%2B", "+");
                    String body = "kw=" + s + "&tbs=" + tbs + "&sign=" + Encryption.enCodeMd5("kw=" + rotation + "tbs=" + tbs + "tiebaclient!!!");
                    JSONObject post = new JSONObject();
                    post = Request.post(SIGN_URL, body);
                    int randomTime = new Random().nextInt(200) + 300;
                    LOGGER.info("等待 {} 毫秒", randomTime);
                    TimeUnit.MILLISECONDS.sleep(randomTime);
                    if ("0".equals(post.getString("error_code"))) {
                        iterator.remove();
                        success.add(rotation);
                        failed.remove(rotation);
                        LOGGER.info(rotation + ": " + "签到成功");
                    } else {
                        failed.add(rotation);
                        LOGGER.warn(rotation + ": " + "签到失败");
                    }
                }
                if (success.size() != followNum - invalid.size()) {
                    // 为防止短时间内多次请求接口，触发风控，设置每一轮签到完等待 5 分钟
                    Thread.sleep(1000 * 60 * 5);
                    /**
                     * 重新获取 tbs
                     * 尝试解决以前第 1 次签到失败，剩余 4 次循环都会失败的错误。
                     */
                    getTbs();
                }
                flag--;
            }
        } catch (Exception e) {
            LOGGER.error("签到部分出现错误 -- " + e);
        }
    }

    /**
     * 发送运行结果到微信，通过 server 酱
     *
     * @param sckey
     * @author srcrs
     * @Time 2020-10-31
     */
    /**   public void send(String sckey) {
       
        String text = "总: " + followNum + " - ";
        text += "成功: " + success.size() + " 失败: " + (followNum - success.size());
        String desp = "共 " + followNum + " 贴吧\n\n";
        desp += "成功: " + success.size() + " 失败: " + (followNum - success.size());
        String body = "text=" + text + "&desp=" + "TiebaSignIn运行结果\n\n" + desp;
        StringEntity entityBody = new StringEntity(body, "UTF-8");
        HttpClient client = HttpClients.createDefault();
        HttpPost httpPost = new HttpPost("https://sc.ftqq.com/" + sckey + ".send");
        httpPost.addHeader("Content-Type", "application/x-www-form-urlencoded");
        httpPost.setEntity(entityBody);
        HttpResponse resp = null;
        String respContent = null;
        try {
            resp = client.execute(httpPost);
            HttpEntity entity = null;
            if (resp.getStatusLine().getStatusCode() < 400) {
                entity = resp.getEntity();
            } else {
                entity = resp.getEntity();
            }
            respContent = EntityUtils.toString(entity, "UTF-8");
            LOGGER.info("server酱推送正常");
        } catch (Exception e) {
            LOGGER.error("server酱发送失败 -- " + e);
        }
    } 
**/
      /**
     * 发送运行结果到微信，通过 PUSHPLUS
     *
     * @param sckey
     * @author srcrs
     * @Time 2020-10-31
     */
     public void send(String sckey) {
        /** 将要推送的数据 */
        String text = "总: " + followNum + " - ";
        text += "成功: " + success.size() + " 失败: " + (followNum - success.size());
        String desp = "共 " + followNum + " 贴吧\n\n";
        desp += "成功: " + success.size() + " 失败: " + (followNum - success.size());
        String body = "text=" + text + "&desp=" + "TiebaSignIn运行结果\n\n" + desp;

try {
            String token = sckey;
            String title = URLEncoder.encode("百度贴吧自动签到", "UTF-8");
            String content = URLEncoder.encode(desp, "UTF-8");
            String urlx = "https://www.pushplus.plus/send?title=" + title + "&content=" + content + "&token=" + token;
            URL url = new URL(urlx);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("GET");

            BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream()));
            String line;
            StringBuilder response = new StringBuilder();

            while ((line = reader.readLine()) != null) {
                response.append(line);
            }
            reader.close();

            System.out.println("Response: " + response.toString());
            connection.disconnect();

        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
