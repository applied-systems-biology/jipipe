package org.hkijena.jipipe.desktop.commons.theme;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.awt.*;
import java.nio.file.Path;
import java.nio.file.Paths;

public class JIPipeDesktopModernThemeStyle {

    private String id = ThemeUtils.DEFAULT_STYLE_ID;
    private Path savePath;

    @JsonProperty("name")
    private String name = ThemeUtils.DEFAULT_STYLE_ID;

    @JsonProperty("brightness")
    private JIPipeDesktopUIThemeBrightness brightness = JIPipeDesktopUIThemeBrightness.Light;

    /*
     * Basic colors
     */

    @JsonProperty("primary")
    private Color primaryColor = new Color(0xA0BDF8);
    @JsonProperty("secondary")
    private Color secondaryColor = new Color(0xaa87de);
    @JsonProperty("success")
    private Color successColor = new Color(0x369650);
    @JsonProperty("danger")
    private Color dangerColor = new Color(0xE55765);
    @JsonProperty("warning")
    private Color warningColor = new Color(0xE58457);
    @JsonProperty("info")
    private Color infoColor = new Color(0x17A2B8);
    /*
     * Semantic BACKGROUND colors (badges, chips): the tinted backdrop a
     * semantic foreground color sits on. Defined per theme (a dark theme
     * needs a dark tint, not a blend toward white), so UI code never derives
     * one from the foreground.
     */
    @JsonProperty("success-background")
    private Color successBackground = new Color(0xEAF6EE);
    @JsonProperty("danger-background")
    private Color dangerBackground = new Color(0xFCEBED);
    @JsonProperty("warning-background")
    private Color warningBackground = new Color(0xFDF1EA);
    @JsonProperty("info-background")
    private Color infoBackground = new Color(0xE8F6F8);
    @JsonProperty("primary-background")
    private Color primaryBackground = new Color(0xEFF5FC);
    @JsonProperty("secondary-background")
    private Color secondaryBackground = new Color(0xF5F0FC);

    /*
     * Font sizes
     */
    @JsonProperty("font-size-huge")
    private int fontSizeHuge = 16;

    @JsonProperty("font-size-large")
    private int fontSizeLarge = 14;

    @JsonProperty("font-size-normal")
    private int fontSizeNormal = 12;

    @JsonProperty("font-size-small")
    private int fontSizeSmall = 11;

    @JsonProperty("font-size-tiny")
    private int fontSizeTiny = 10;

    /*
     * Text colors
     */

    @JsonProperty("text-foreground")
    private Color textForeground = new Color(0);
    @JsonProperty("text-foreground-secondary")
    private Color textMuted = new Color(0x6c707e);
    @JsonProperty("text-foreground-inverted")
    private Color textForegroundInverted = new Color(0xFFFFFF);
    @JsonProperty("text-foreground-secondary-inverted")
    private Color textMutedInverted = new Color(0xebecf0);
    @JsonProperty("text-foreground-link")
    private Color textLink = new Color(0x67A5E0);
    @JsonProperty("text-caret")
    private Color textCaret = new Color(0);

    /*
     * Panels/windows
     */
    @JsonProperty("window-background")
    private Color windowBackground = new Color(0xEBECF0);
    @JsonProperty("panel-background")
    private Color panelBackground = new Color(0xFFFFFF);
    @JsonProperty("menu-background")
    private Color menuBackground = new Color(0xFFFFFF);
    @JsonProperty("border-color")
    private Color borderColor = new Color(0xdedee2);

    /*
     * Scroll bar
     */
    @JsonProperty("scrollbar-thumb")
    private Color scrollBarThumb = new Color(0xd7d7d7);

    /*
     * Tab panel
     */
    @JsonProperty("tab-selected-background")
    private Color tabSelectedBackground = new Color(0xE1EAFF);
    @JsonProperty("tab-selected-highlight")
    private Color tabSelectedHighlight = new Color(0xa0bdf8);

    /*
     * Selection
     */
    @JsonProperty("selection-background")
    private Color selectionBackground = new Color(0xDFE1E5);
    @JsonProperty("selection-highlight")
    private Color selectionHighlight = new Color(0xE1EAFF);
    @JsonProperty("selection-foreground")
    private Color selectionForeground = Color.BLACK;

    /*
     * Lists/tables
     */
    @JsonProperty("list-alternate-background")
    private Color listAlternateBackground = new Color(0xF5F8FE);

    /*
     * Buttons
     */
    @JsonProperty("button-background")
    private Color buttonBackground = Color.WHITE;

    @JsonProperty("button-disabled-background")
    private Color buttonDisabledBackground = new Color(0xF7F8FA);

    @JsonProperty("button-toggled")
    private Color buttonToggled = new Color(0xCFCCD5);

    /*
     * Parameter action buttons (UIUtils.createParameterButton)
     */
    @JsonProperty("parameter-action-background")
    private Color parameterActionBackground = new Color(0xEBECF0);

    @JsonProperty("parameter-action-highlighted-background")
    private Color parameterActionHighlightedBackground = new Color(0xC4D6FB);

    /*
     * Forms/fields
     */
    @JsonProperty("form-background")
    private Color formBackground = Color.WHITE;
    @JsonProperty("form-disabled-background")
    private Color formDisabledBackground = new Color(0xF7F8FA);
    @JsonProperty("form-foreground")
    private Color formForeground = Color.BLACK;

    /*
     * Viewports
     */
    @JsonProperty("viewport-background")
    private Color viewportBackground = Color.WHITE;

    /*
     * Tooltips
     */

    @JsonProperty("tooltip-background")
    private Color tooltipBackground = new Color(0xFFFFFF);
    @JsonProperty("tooltip-foreground")
    private Color tooltipForeground = Color.BLACK;

    /*
     * Categories
     */
    @JsonProperty("category-background")
    private Color categoryBackground = new Color(0xe8effe);

    @JsonProperty("category-border")
    private Color categoryBorder = new Color(0xe8effe);

    /*
     * Graph/Nodes
     */

    @JsonProperty("node-highlight-border")
    private Color nodeHighlightBorder = new Color(0x737880);

    @JsonProperty("node-slot-background")
    private Color nodeSlotBackground = new Color(0xFAFAFA);

    @JsonProperty("node-slot-cached")
    private Color nodeSlotCached = new Color(0x95c2a8);

    @JsonProperty("node-slot-disconnected")
    private Color nodeSlotDisconnected = new Color(0xc36262);

    @JsonProperty("node-slot-cache-empty")
    private Color nodeSlotCacheEmpty = new Color(0xC8C8C8);

    @JsonProperty("node-fill-saturation")
    private float nodeFillSaturation = 0.15f;

    @JsonProperty("node-fill-brightness")
    private float nodeFillBrightness = 0.8f;

    @JsonProperty("node-border-saturation")
    private float nodeBorderSaturation = 0.2f;

    @JsonProperty("node-border-brightness")
    private float nodeBorderBrightness = 0.5f;

    /*
     * Node framework pattern
     */
    @JsonProperty("show-node-framework-pattern")
    private boolean showNodeFrameworkPattern = true;

    @JsonProperty("node-pattern-ink")
    private Color nodePatternInk = Color.WHITE;

    @JsonProperty("node-pattern-opacity")
    private float nodePatternOpacity = 0.3f;

    @JsonProperty("show-node-framework-badge")
    private boolean showNodeFrameworkBadge = true;

    @JsonProperty("edge-border-color-default")
    private Color edgeBorderColorDefault = new Color(0x737880);

    @JsonProperty("edge-border-color-convert")
    private Color edgeBorderColorConvert = new Color(0x2957C2);


    /*
     * Islands/panels
     */

    @JsonProperty("corner-radius")
    private int islandsCornerRadius = 15;

    @JsonProperty("draw-island-border")
    private boolean islandsDrawBorder = false;

    @JsonProperty("islands-border-color")
    private Color islandsBorderColor = new Color(0xdedee2);

    public JIPipeDesktopModernThemeStyle() {
    }

    public JIPipeDesktopModernThemeStyle(JIPipeDesktopModernThemeStyle other) {
        this.id = other.id;
        this.savePath = other.savePath;
        this.name = other.name;
        this.brightness = other.brightness;
        this.primaryColor = other.primaryColor;
        this.secondaryColor = other.secondaryColor;
        this.successColor = other.successColor;
        this.dangerColor = other.dangerColor;
        this.warningColor = other.warningColor;
        this.infoColor = other.infoColor;
        this.successBackground = other.successBackground;
        this.dangerBackground = other.dangerBackground;
        this.warningBackground = other.warningBackground;
        this.infoBackground = other.infoBackground;
        this.primaryBackground = other.primaryBackground;
        this.secondaryBackground = other.secondaryBackground;
        this.fontSizeHuge = other.fontSizeHuge;
        this.fontSizeLarge = other.fontSizeLarge;
        this.fontSizeNormal = other.fontSizeNormal;
        this.fontSizeSmall = other.fontSizeSmall;
        this.fontSizeTiny = other.fontSizeTiny;
        this.textForeground = other.textForeground;
        this.textMuted = other.textMuted;
        this.textForegroundInverted = other.textForegroundInverted;
        this.textMutedInverted = other.textMutedInverted;
        this.textLink = other.textLink;
        this.textCaret = other.textCaret;
        this.windowBackground = other.windowBackground;
        this.panelBackground = other.panelBackground;
        this.menuBackground = other.menuBackground;
        this.borderColor = other.borderColor;
        this.scrollBarThumb = other.scrollBarThumb;
        this.tabSelectedBackground = other.tabSelectedBackground;
        this.tabSelectedHighlight = other.tabSelectedHighlight;
        this.selectionBackground = other.selectionBackground;
        this.selectionHighlight = other.selectionHighlight;
        this.selectionForeground = other.selectionForeground;
        this.listAlternateBackground = other.listAlternateBackground;
        this.buttonBackground = other.buttonBackground;
        this.buttonDisabledBackground = other.buttonDisabledBackground;
        this.buttonToggled = other.buttonToggled;
        this.parameterActionBackground = other.parameterActionBackground;
        this.parameterActionHighlightedBackground = other.parameterActionHighlightedBackground;
        this.formBackground = other.formBackground;
        this.formDisabledBackground = other.formDisabledBackground;
        this.formForeground = other.formForeground;
        this.viewportBackground = other.viewportBackground;
        this.tooltipBackground = other.tooltipBackground;
        this.tooltipForeground = other.tooltipForeground;
        this.categoryBackground = other.categoryBackground;
        this.categoryBorder = other.categoryBorder;
        this.nodeHighlightBorder = other.nodeHighlightBorder;
        this.nodeSlotBackground = other.nodeSlotBackground;
        this.nodeSlotCached = other.nodeSlotCached;
        this.nodeSlotDisconnected = other.nodeSlotDisconnected;
        this.nodeSlotCacheEmpty = other.nodeSlotCacheEmpty;
        this.nodeFillSaturation = other.nodeFillSaturation;
        this.nodeFillBrightness = other.nodeFillBrightness;
        this.nodeBorderSaturation = other.nodeBorderSaturation;
        this.nodeBorderBrightness = other.nodeBorderBrightness;
        this.showNodeFrameworkPattern = other.showNodeFrameworkPattern;
        this.nodePatternInk = other.nodePatternInk;
        this.nodePatternOpacity = other.nodePatternOpacity;
        this.showNodeFrameworkBadge = other.showNodeFrameworkBadge;
        this.edgeBorderColorDefault = other.edgeBorderColorDefault;
        this.edgeBorderColorConvert = other.edgeBorderColorConvert;
        this.islandsCornerRadius = other.islandsCornerRadius;
        this.islandsDrawBorder = other.islandsDrawBorder;
        this.islandsBorderColor = other.islandsBorderColor;
    }

    public static void main(String[] args) {
        JsonUtils.saveToFile(new JIPipeDesktopModernThemeStyle(), Paths.get("/home/ruman/style.json"));
    }

    public Color getEdgeBorderColorDefault() {
        return edgeBorderColorDefault;
    }

    public void setEdgeBorderColorDefault(Color edgeBorderColorDefault) {
        this.edgeBorderColorDefault = edgeBorderColorDefault;
    }

    public Color getEdgeBorderColorConvert() {
        return edgeBorderColorConvert;
    }

    public void setEdgeBorderColorConvert(Color edgeBorderColorConvert) {
        this.edgeBorderColorConvert = edgeBorderColorConvert;
    }

    public boolean isIslandsDrawBorder() {
        return islandsDrawBorder;
    }

    public void setIslandsDrawBorder(boolean islandsDrawBorder) {
        this.islandsDrawBorder = islandsDrawBorder;
    }

    public Color getIslandsBorderColor() {
        return islandsBorderColor;
    }

    public void setIslandsBorderColor(Color islandsBorderColor) {
        this.islandsBorderColor = islandsBorderColor;
    }

    public int getFontSizeHuge() {
        return fontSizeHuge;
    }

    public void setFontSizeHuge(int fontSizeHuge) {
        this.fontSizeHuge = fontSizeHuge;
    }

    public int getFontSizeLarge() {
        return fontSizeLarge;
    }

    public void setFontSizeLarge(int fontSizeLarge) {
        this.fontSizeLarge = fontSizeLarge;
    }

    public int getFontSizeNormal() {
        return fontSizeNormal;
    }

    public void setFontSizeNormal(int fontSizeNormal) {
        this.fontSizeNormal = fontSizeNormal;
    }

    public int getFontSizeSmall() {
        return fontSizeSmall;
    }

    public void setFontSizeSmall(int fontSizeSmall) {
        this.fontSizeSmall = fontSizeSmall;
    }

    public int getFontSizeTiny() {
        return fontSizeTiny;
    }

    public void setFontSizeTiny(int fontSizeTiny) {
        this.fontSizeTiny = fontSizeTiny;
    }

    public Color getViewportBackground() {
        return viewportBackground;
    }

    public void setViewportBackground(Color viewportBackground) {
        this.viewportBackground = viewportBackground;
    }

    public Color getSelectionHighlight() {
        return selectionHighlight;
    }

    public void setSelectionHighlight(Color selectionHighlight) {
        this.selectionHighlight = selectionHighlight;
    }

    public Color getTabSelectedBackground() {
        return tabSelectedBackground;
    }

    public void setTabSelectedBackground(Color tabSelectedBackground) {
        this.tabSelectedBackground = tabSelectedBackground;
    }

    public Color getTabSelectedHighlight() {
        return tabSelectedHighlight;
    }

    public void setTabSelectedHighlight(Color tabSelectedHighlight) {
        this.tabSelectedHighlight = tabSelectedHighlight;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Color getMenuBackground() {
        return menuBackground;
    }

    public void setMenuBackground(Color menuBackground) {
        this.menuBackground = menuBackground;
    }

    public JIPipeDesktopUIThemeBrightness getBrightness() {
        return brightness;
    }

    public void setBrightness(JIPipeDesktopUIThemeBrightness brightness) {
        this.brightness = brightness;
    }

    public Color getPrimaryColor() {
        return primaryColor;
    }

    public void setPrimaryColor(Color primaryColor) {
        this.primaryColor = primaryColor;
    }

    public Color getSecondaryColor() {
        return secondaryColor;
    }

    public void setSecondaryColor(Color secondaryColor) {
        this.secondaryColor = secondaryColor;
    }

    public Color getSuccessColor() {
        return successColor;
    }

    public void setSuccessColor(Color successColor) {
        this.successColor = successColor;
    }

    public Color getDangerColor() {
        return dangerColor;
    }

    public void setDangerColor(Color dangerColor) {
        this.dangerColor = dangerColor;
    }

    public Color getWarningColor() {
        return warningColor;
    }

    public void setWarningColor(Color warningColor) {
        this.warningColor = warningColor;
    }

    public Color getInfoColor() {
        return infoColor;
    }

    public void setInfoColor(Color infoColor) {
        this.infoColor = infoColor;
    }

    public Color getSuccessBackground() {
        return successBackground;
    }

    public void setSuccessBackground(Color successBackground) {
        this.successBackground = successBackground;
    }

    public Color getDangerBackground() {
        return dangerBackground;
    }

    public void setDangerBackground(Color dangerBackground) {
        this.dangerBackground = dangerBackground;
    }

    public Color getWarningBackground() {
        return warningBackground;
    }

    public void setWarningBackground(Color warningBackground) {
        this.warningBackground = warningBackground;
    }

    public Color getInfoBackground() {
        return infoBackground;
    }

    public void setInfoBackground(Color infoBackground) {
        this.infoBackground = infoBackground;
    }

    public Color getPrimaryBackground() {
        return primaryBackground;
    }

    public void setPrimaryBackground(Color primaryBackground) {
        this.primaryBackground = primaryBackground;
    }

    public Color getSecondaryBackground() {
        return secondaryBackground;
    }

    public void setSecondaryBackground(Color secondaryBackground) {
        this.secondaryBackground = secondaryBackground;
    }

    public Color getTextForeground() {
        return textForeground;
    }

    public void setTextForeground(Color textForeground) {
        this.textForeground = textForeground;
    }

    public Color getTextMuted() {
        return textMuted;
    }

    public void setTextMuted(Color textMuted) {
        this.textMuted = textMuted;
    }

    public Color getWindowBackground() {
        return windowBackground;
    }

    public void setWindowBackground(Color windowBackground) {
        this.windowBackground = windowBackground;
    }

    public Color getPanelBackground() {
        return panelBackground;
    }

    public void setPanelBackground(Color panelBackground) {
        this.panelBackground = panelBackground;
    }

    public Color getBorderColor() {
        return borderColor;
    }

    public void setBorderColor(Color borderColor) {
        this.borderColor = borderColor;
    }

    public Color getScrollBarThumb() {
        return scrollBarThumb;
    }

    public void setScrollBarThumb(Color scrollBarThumb) {
        this.scrollBarThumb = scrollBarThumb;
    }

    public Color getSelectionBackground() {
        return selectionBackground;
    }

    public void setSelectionBackground(Color selectionBackground) {
        this.selectionBackground = selectionBackground;
    }

    public Color getSelectionForeground() {
        return selectionForeground;
    }

    public void setSelectionForeground(Color selectionForeground) {
        this.selectionForeground = selectionForeground;
    }

    public Color getButtonBackground() {
        return buttonBackground;
    }

    public void setButtonBackground(Color buttonBackground) {
        this.buttonBackground = buttonBackground;
    }

    public Color getButtonToggled() {
        return buttonToggled;
    }

    public void setButtonToggled(Color buttonToggled) {
        this.buttonToggled = buttonToggled;
    }

    public Color getParameterActionBackground() {
        return parameterActionBackground;
    }

    public void setParameterActionBackground(Color parameterActionBackground) {
        this.parameterActionBackground = parameterActionBackground;
    }

    public Color getParameterActionHighlightedBackground() {
        return parameterActionHighlightedBackground;
    }

    public void setParameterActionHighlightedBackground(Color parameterActionHighlightedBackground) {
        this.parameterActionHighlightedBackground = parameterActionHighlightedBackground;
    }

    public Color getFormBackground() {
        return formBackground;
    }

    public void setFormBackground(Color formBackground) {
        this.formBackground = formBackground;
    }

    public Color getFormForeground() {
        return formForeground;
    }

    public void setFormForeground(Color formForeground) {
        this.formForeground = formForeground;
    }

    public Color getTooltipBackground() {
        return tooltipBackground;
    }

    public void setTooltipBackground(Color tooltipBackground) {
        this.tooltipBackground = tooltipBackground;
    }

    public Color getTooltipForeground() {
        return tooltipForeground;
    }

    public void setTooltipForeground(Color tooltipForeground) {
        this.tooltipForeground = tooltipForeground;
    }

    public Color getTextForegroundInverted() {
        return textForegroundInverted;
    }

    public void setTextForegroundInverted(Color textForegroundInverted) {
        this.textForegroundInverted = textForegroundInverted;
    }

    public Color getTextMutedInverted() {
        return textMutedInverted;
    }

    public void setTextMutedInverted(Color textMutedInverted) {
        this.textMutedInverted = textMutedInverted;
    }

    public Color getListAlternateBackground() {
        return listAlternateBackground;
    }

    public void setListAlternateBackground(Color listAlternateBackground) {
        this.listAlternateBackground = listAlternateBackground;
    }

    public Color getButtonDisabledBackground() {
        return buttonDisabledBackground;
    }

    public void setButtonDisabledBackground(Color buttonDisabledBackground) {
        this.buttonDisabledBackground = buttonDisabledBackground;
    }

    public Color getTextCaret() {
        return textCaret;
    }

    public void setTextCaret(Color textCaret) {
        this.textCaret = textCaret;
    }

    public Color getFormDisabledBackground() {
        return formDisabledBackground;
    }

    public void setFormDisabledBackground(Color formDisabledBackground) {
        this.formDisabledBackground = formDisabledBackground;
    }

    public Color getIconBaseColor() {
        if (brightness == JIPipeDesktopUIThemeBrightness.Light) {
            return new Color(0x6c707e);
        } else {
            return new Color(0xced0d6);
        }
    }

    public Color getCategoryBackground() {
        return categoryBackground;
    }

    public void setCategoryBackground(Color categoryBackground) {
        this.categoryBackground = categoryBackground;
    }

    public Color getCategoryBorder() {
        return categoryBorder;
    }

    public void setCategoryBorder(Color categoryBorder) {
        this.categoryBorder = categoryBorder;
    }

    public Color getTextLink() {
        return textLink;
    }

    public void setTextLink(Color textLink) {
        this.textLink = textLink;
    }

    public Color getNodeSlotBackground() {
        return nodeSlotBackground;
    }

    public void setNodeSlotBackground(Color nodeSlotBackground) {
        this.nodeSlotBackground = nodeSlotBackground;
    }

    public Color getNodeSlotCached() {
        return nodeSlotCached;
    }

    public void setNodeSlotCached(Color nodeSlotCached) {
        this.nodeSlotCached = nodeSlotCached;
    }

    public Color getNodeSlotDisconnected() {
        return nodeSlotDisconnected;
    }

    public void setNodeSlotDisconnected(Color nodeSlotDisconnected) {
        this.nodeSlotDisconnected = nodeSlotDisconnected;
    }

    public Color getNodeSlotCacheEmpty() {
        return nodeSlotCacheEmpty;
    }

    public void setNodeSlotCacheEmpty(Color nodeSlotCacheEmpty) {
        this.nodeSlotCacheEmpty = nodeSlotCacheEmpty;
    }

    public Color getNodeHighlightBorder() {
        return nodeHighlightBorder;
    }

    public void setNodeHighlightBorder(Color nodeHighlightBorder) {
        this.nodeHighlightBorder = nodeHighlightBorder;
    }

    public float getNodeFillSaturation() {
        return nodeFillSaturation;
    }

    public void setNodeFillSaturation(float nodeFillSaturation) {
        this.nodeFillSaturation = nodeFillSaturation;
    }

    public float getNodeFillBrightness() {
        return nodeFillBrightness;
    }

    public void setNodeFillBrightness(float nodeFillBrightness) {
        this.nodeFillBrightness = nodeFillBrightness;
    }

    public float getNodeBorderSaturation() {
        return nodeBorderSaturation;
    }

    public void setNodeBorderSaturation(float nodeBorderSaturation) {
        this.nodeBorderSaturation = nodeBorderSaturation;
    }

    public float getNodeBorderBrightness() {
        return nodeBorderBrightness;
    }

    public void setNodeBorderBrightness(float nodeBorderBrightness) {
        this.nodeBorderBrightness = nodeBorderBrightness;
    }

    public boolean isShowNodeFrameworkPattern() {
        return showNodeFrameworkPattern;
    }

    public void setShowNodeFrameworkPattern(boolean showNodeFrameworkPattern) {
        this.showNodeFrameworkPattern = showNodeFrameworkPattern;
    }

    public Color getNodePatternInk() {
        return nodePatternInk;
    }

    public void setNodePatternInk(Color nodePatternInk) {
        this.nodePatternInk = nodePatternInk;
    }

    public float getNodePatternOpacity() {
        return nodePatternOpacity;
    }

    public void setNodePatternOpacity(float nodePatternOpacity) {
        this.nodePatternOpacity = nodePatternOpacity;
    }

    public boolean isShowNodeFrameworkBadge() {
        return showNodeFrameworkBadge;
    }

    public void setShowNodeFrameworkBadge(boolean showNodeFrameworkBadge) {
        this.showNodeFrameworkBadge = showNodeFrameworkBadge;
    }

    public int getIslandsCornerRadius() {
        return Math.max(0, Math.min(32, islandsCornerRadius));
    }

    public void setIslandsCornerRadius(int islandsCornerRadius) {
        this.islandsCornerRadius = islandsCornerRadius;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public Path getSavePath() {
        return savePath;
    }

    public void setSavePath(Path savePath) {
        this.savePath = savePath;
    }

    public boolean isBuiltIn() {
        return savePath == null;
    }
}
