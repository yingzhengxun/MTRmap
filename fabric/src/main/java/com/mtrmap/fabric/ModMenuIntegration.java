package com.mtrmap.fabric;

import com.mtrmap.client.SettingsScreen;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/**
 * Fabric 模组菜单（ModMenu）入口：在模组列表里给 rbmm 加一个「配置」按钮，
 * 点开就是游戏内的设置界面。没有安装 ModMenu 时这个类不会被加载。
 */
public class ModMenuIntegration implements ModMenuApi {

    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return SettingsScreen::new;
    }
}
