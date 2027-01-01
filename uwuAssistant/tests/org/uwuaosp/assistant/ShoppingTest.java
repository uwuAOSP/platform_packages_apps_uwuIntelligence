/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

import java.util.List;

public class ShoppingTest {
    static int count;

    static void check(boolean test) {
        if (!test) throw new AssertionError("Shopping case " + count);
        count++;
    }

    static String row(String id, String title, String price) {
        return "<li id=p" + id + "><p class=name><a name=itemlist-title href='//product.dangdang.com/"
                + id + ".html'>" + title + "</a></p><p class=price><span class=search_now_price>"
                + price + "</span><span class=search_pre_price>¥98</span></p>"
                + "<div class=shop_button><a class=search_btn_cart name=Buy "
                + "href='javascript:AddToShoppingCart(" + id + ")'>加入购物车</a></div></li>";
    }

    static String page(String rows) {
        return "<ul id=search_nature_rg>" + rows + "</ul>";
    }

    public static void main(String[] args) {
        TestStrings.use(java.util.Locale.CHINA);
        Shopping s = new Shopping("三体");
        check(s.getEndpoint().endsWith("%C8%FD%CC%E5"));
        String a = row("12345", "三体", "&yen;10.09");
        String b = row("12346", "<b>三体</b>２", "￥9.9");
        String c = row("12347", "三体3", "¥9.90");
        List<Offer> offers = s.parse(page(a + b + c + b));
        check(offers.size() == 3);
        check(offers.get(0).getId().equals("12346") && offers.get(0).getCents() == 990);
        check(offers.get(1).getPrice().equals("¥9.90"));
        check(offers.get(2).getCents() == 1009);
        check(offers.get(2).getUrl().equals("https://product.dangdang.com/12345.html"));
        check(s.summary(offers).contains("2 件并列最低"));
        check(s.summary(s.parse(page(a))).contains("无法比价"));
        check(s.summary(s.parse(page(""))).contains("没有"));
        check(s.parse(page(a + a.replace("10.09", "11"))).isEmpty());
        check(new Shopping("三体 2").parse(page(a + b + c)).size() == 1);
        check(new Shopping("三体 4").parse(page(a + b + c)).isEmpty());
        check(s.summary(offers).contains("三体２") && s.summary(offers).contains("第一页"));
        String goods = page(row("12345", "水杯 １５００ＭＬ", "¥20") + row("12346", "水杯 500mL", "¥35"));
        check(new Shopping("水杯 500ML").parse(goods).size() == 1);
        check(new Shopping("水杯 500ML").parse(goods).get(0).getId().equals("12346"));
        check(new Shopping("水杯 500").parse(goods).size() == 1);
        check(new Shopping("水杯 50").parse(goods).isEmpty());
        check(new Shopping("水杯 500ml").parse(page(row("12345", "水杯 1.500ml", "¥25"))).isEmpty());
        check(new Shopping("A15").parse(page(row("12345", "手机 A150", "¥25"))).isEmpty());
        check(new Shopping("A15").parse(page(row("12345", "手机 XA15", "¥25"))).isEmpty());
        for (String value : new String[]{"¥0", "¥-3", "¥12345678", "¥1.999", "¥3-8", "¥3起", "¥NaN", "15"}) {
            check(s.parse(page(row("12345", "三体", value))).isEmpty());
        }
        for (String tag : new String[]{"缺货", "预售", "暂不销售", "二手", "定金", "售罄", "电子书", "\u202E"}) {
            check(s.parse(page(a.replace("三体", "三体" + tag))).isEmpty());
        }
        for (String bad : new String[]{a.replace("//product", "//other"), a.replace(".com/", ".com.example/"),
                a.replace("12345.html", "12346.html"), a.replace("(12345)", "(12349)"),
                a.replace("javascript:AddToShoppingCart(12345)", "//product.dangdang.com/12345.html"),
                a.replace("12345", "00"), a.replace("加入购物车", "到货通知"), a.replace("三体", "科幻")}) {
            check(s.parse(page(bad)).isEmpty());
        }
        check(((Reply.Control) RouterTest.decode("{\"action\":\"compare_prices\",\"query\":\" 三体 \"}"))
                .getCommand().getShopping().equals(s));
        check(RouterTest.decode("{\"action\":\"offer_pick\",\"index\":5}").equals(new Reply.OfferPick(5)));
        for (String invalid : new String[]{"0", "6", "true", "1.5", "\"1\"", "null"}) {
            try {
                RouterTest.decode("{\"action\":\"offer_pick\",\"index\":" + invalid + "}");
                throw new AssertionError("Invalid selection");
            } catch (IllegalArgumentException expected) { count++; }
        }
        for (String q : new String[]{"", "  ", "a\nb", "a\u200bb", "a".repeat(61)}) {
            try {
                new Shopping(q);
                throw new AssertionError("Invalid query");
            } catch (IllegalArgumentException expected) { count++; }
        }
        TestStrings.use(java.util.Locale.ENGLISH);
        check(s.summary(offers).contains("2 share the lowest price of ¥9.90"));
        check(s.summary(s.parse(page(""))).contains("No verified price"));
        System.out.println(count + " shopping checks passed");
    }
}
