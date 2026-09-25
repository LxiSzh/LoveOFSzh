package com.lx.loveofszh.entity.nineonewither;

import com.lx.loveofszh.entity.nineonewither.client.BossBar;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * 九一凋零接口——保留 BigDecimal 血量接口，供 BossBar 显示超大数字血量。
 */
public interface NinetyOneInterface {
    UUID getUUIDtrue();

    BigDecimal getTH();

    void setTH(BigDecimal health);

    BigDecimal getTrueMaxHealth();
}
