package com.phoneserver.app.core;

import java.net.URI;
import java.util.Locale;

/**
 * v2.5.5: admin auto-login. The user saves each site's admin
 * account/password once in 「后台设置」; tapping 「进入网站后台」
 * then opens the site's own admin inside the app and fills the
 * login form for them.
 *
 * Safety rules baked in here:
 *  - credentials are only ever filled on a loopback page
 *    (127.0.0.1 / localhost), never on an external site, so a
 *    redirect or a look-alike page cannot harvest them;
 *  - the fill runs at most once per opening (no retry loop when
 *    the password is wrong);
 *  - a captcha / second-factor field stops the auto-submit: the
 *    account and password are filled, the person types the code.
 *
 * This class is pure Java so the script generation, the loopback
 * check and the field-name matching are unit-tested on desktop.
 * A common site login form (admin/login.php: text name=username,
 * password name=password, hidden CSRF field, submit button) is
 * the reference shape.
 */
public final class AdminLoginCore {

    private AdminLoginCore() { }

    /** Common username field names/ids, best first. */
    public static final String[] USERNAME_FIELDS = {
            "username", "user_name", "admin_name", "adminname",
            "account", "login_name", "loginname", "user", "admin",
            "name", "email", "mail", "mobile", "phone", "tel",
    };

    /** Common password field names/ids. */
    public static final String[] PASSWORD_FIELDS = {
            "password", "passwd", "pwd", "pass", "admin_password",
            "adminpassword", "user_password",
    };

    /** Field-name fragments that mean "a human must type this". */
    public static final String[] CAPTCHA_WORDS = {
            "captcha", "verify", "verification", "vcode", "checkcode",
            "seccode", "authcode", "otp", "totp", "2fa", "mfa",
            "验证码", "校验码", "动态码", "二次验证",
    };

    /** True when the URL is this phone's own site (loopback only). */
    public static boolean isLocalSiteUrl(String url) {
        if (url == null) return false;
        try {
            URI u = new URI(url.trim());
            String scheme = u.getScheme();
            if (!"http".equalsIgnoreCase(scheme)
                    && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            String host = u.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            return host.equals("127.0.0.1") || host.equals("localhost")
                    || host.equals("::1") || host.equals("[::1]");
        } catch (Exception e) {
            return false;
        }
    }

    /** One decision point for the WebView: fill or not. */
    public static boolean shouldAutoFill(String url, boolean enabled,
                                         boolean hasUsername,
                                         boolean hasPassword,
                                         boolean alreadyTried) {
        return enabled && hasUsername && hasPassword && !alreadyTried
                && isLocalSiteUrl(url);
    }

    public static boolean isCaptchaFieldName(String nameOrId) {
        if (nameOrId == null) return false;
        String s = nameOrId.toLowerCase(Locale.ROOT);
        for (String w : CAPTCHA_WORDS) {
            if (s.contains(w)) return true;
        }
        return false;
    }

    /** Escape a value for embedding in a single-quoted JS string. */
    public static String escapeJs(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '\'': sb.append("\\'"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '<': sb.append("\\u003c"); break;
                case '>': sb.append("\\u003e"); break;
                case '&': sb.append("\\u0026"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    private static String jsArray(String[] items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.length; i++) {
            if (i > 0) sb.append(',');
            sb.append('\'').append(escapeJs(items[i])).append('\'');
        }
        return sb.append(']').toString();
    }

    /**
     * The fill-and-submit script. Evaluates to one of:
     * "submitted" (filled and submitted), "captcha" (filled, left
     * for the person to type the code), "no-password" (no login
     * form on this page, e.g. already logged in), "already"
     * (ran before on this page), "error".
     */
    public static String buildAutoFillScript(String username,
                                             String password) {
        return "(function(){try{"
                + "if(window.__psAutoLoginDone)return 'already';"
                + "var U='" + escapeJs(username) + "',P='"
                + escapeJs(password) + "';"
                + "var UN=" + jsArray(USERNAME_FIELDS) + ";"
                + "var PN=" + jsArray(PASSWORD_FIELDS) + ";"
                + "var CW=" + jsArray(CAPTCHA_WORDS) + ";"
                + "function vis(el){if(!el)return false;"
                + "var s=getComputedStyle(el);"
                + "return s.display!=='none'&&s.visibility!=='hidden'"
                + "&&el.getClientRects().length>0;}"
                + "function key(el){return ((el.name||'')+' '+(el.id||'')"
                + "+' '+(el.autocomplete||'')+' '+(el.placeholder||''))"
                + ".toLowerCase();}"
                + "function hasWord(el,words){var k=key(el);"
                + "for(var i=0;i<words.length;i++)"
                + "if(k.indexOf(words[i])>=0)return true;return false;}"
                + "function exactName(el,names){"
                + "var n=(el.name||'').toLowerCase(),"
                + "d=(el.id||'').toLowerCase();"
                + "for(var i=0;i<names.length;i++)"
                + "if(n===names[i]||d===names[i])return true;"
                + "return false;}"
                + "var passes=[].slice.call(document.querySelectorAll("
                + "'input[type=\"password\"]')).filter(vis);"
                + "if(!passes.length)return 'no-password';"
                + "var pass=passes[0];"
                + "for(var i=0;i<passes.length;i++)"
                + "if(exactName(passes[i],PN)){pass=passes[i];break;}"
                + "var form=pass.form||document;"
                + "var inputs=[].slice.call(form.querySelectorAll('input'));"
                + "function textish(el){var t=(el.type||'text')"
                + ".toLowerCase();return t==='text'||t==='email'"
                + "||t==='tel'||t==='number'||t==='';}"
                + "var user=null;"
                + "for(var j=0;j<UN.length&&!user;j++)"
                + "for(var i2=0;i2<inputs.length;i2++){var el=inputs[i2];"
                + "if(vis(el)&&textish(el)&&exactName(el,[UN[j]]))"
                + "{user=el;break;}}"
                + "if(!user)for(var i3=0;i3<inputs.length;i3++){"
                + "var e3=inputs[i3];if(e3===pass)break;"
                + "if(vis(e3)&&textish(e3)&&!hasWord(e3,CW))"
                + "{user=e3;break;}}"
                + "var captcha=false;"
                + "for(var i4=0;i4<inputs.length;i4++){var e4=inputs[i4];"
                + "if(e4!==user&&e4!==pass&&vis(e4)&&textish(e4))"
                + "{if(hasWord(e4,CW)||e4.value==='')captcha=true;}}"
                + "var imgs=form.querySelectorAll?form.querySelectorAll('img'):[];"
                + "for(var i5=0;i5<imgs.length;i5++){"
                + "var im=((imgs[i5].src||'')+' '+(imgs[i5].id||'')+' '"
                + "+(imgs[i5].className||'')).toLowerCase();"
                + "if(im.indexOf('captcha')>=0||im.indexOf('verify')>=0)"
                + "captcha=true;}"
                + "function setVal(el,v){if(!el)return;el.focus();"
                + "var proto=Object.getPrototypeOf(el);"
                + "var desc=Object.getOwnPropertyDescriptor(proto,'value');"
                + "if(desc&&desc.set)desc.set.call(el,v);else el.value=v;"
                + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                + "el.dispatchEvent(new KeyboardEvent('keyup',"
                + "{bubbles:true}));}"
                + "setVal(user,U);setVal(pass,P);"
                + "window.__psAutoLoginDone=true;"
                + "if(captcha)return 'captcha';"
                + "var btn=form.querySelector?form.querySelector("
                + "'button[type=\"submit\"],input[type=\"submit\"],"
                + "button:not([type])'):null;"
                + "if(btn){btn.click();return 'submitted';}"
                + "if(form.requestSubmit){form.requestSubmit();"
                + "return 'submitted';}"
                + "if(form.submit){form.submit();return 'submitted';}"
                + "return 'filled';"
                + "}catch(e){return 'error';}})()";
    }

    /** After submitting: is a login form still showing? "1"/"0". */
    public static String buildHasLoginFormScript() {
        return "(function(){try{var ps=document.querySelectorAll("
                + "'input[type=\"password\"]');for(var i=0;i<ps.length;i++){"
                + "var s=getComputedStyle(ps[i]);"
                + "if(s.display!=='none'&&s.visibility!=='hidden'"
                + "&&ps[i].getClientRects().length>0)return '1';}"
                + "return '0';}catch(e){return '0';}})()";
    }

    /** Plain-language note for a fill result, or null to stay quiet. */
    public static String resultMessage(String result) {
        if (result == null) return null;
        switch (result) {
            case "submitted":
                return "已自动填好账号密码，正在进入后台…";
            case "captcha":
                return "账号密码已自动填好，这个后台还要填验证码，"
                        + "填完点登录就行。";
            case "filled":
                return "账号密码已自动填好，点登录就能进。";
            case "error":
                return "自动填写没成功，你手动填一下就行，"
                        + "或者到「后台设置」里检查账号密码。";
            default:
                return null; // no-password / already: nothing to say
        }
    }

    /** Shown when the login form is still there after auto-submit. */
    public static final String STILL_ON_LOGIN_MESSAGE =
            "自动登录没进去，可能是账号密码不对。你可以手动填，"
                    + "或者回 APP 的「后台设置」里改一下。";
}
