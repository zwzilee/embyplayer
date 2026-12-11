package com.yamada.embypocket;

/** Built-in typography, geometry and motion for both Lumen modes. */
final class StyleTokens {
    String fontFamily = "sans-serif", fontFile = "", textAlignment = "start";
    float fontScale = 1f, titleSize = 24f, bodySize = 14f, captionSize = 11f;
    float navTextSize = 10.5f, lineHeight = 1.12f, letterSpacing = 0f;
    int fontWeight = 400, titleWeight = 700;
    boolean italic = false;

    float buttonHeight = 46f, buttonRadius = 23f, buttonBorder = 1f;
    float inputHeight = 46f, inputRadius = 14f;
    float switchWidth = 44f, switchHeight = 26f, sliderThickness = 3f, controlScale = 1f;
    String buttonStyle = "filled";
    int buttonColor = 0, buttonTextColor = 0, inputColor = 0;

    float spacingScale = 1f, pagePadding = 16f, cardGap = 10f, cardRadius = 18f;
    float posterWidth = 168f, libraryPosterWidth = 112f, posterAspect = 1.5f, heroHeight = 470f;
    float libraryCardWidth = 264f, libraryCardHeight = 148f, homeSurfaceOpacity = 0.92f;
    // Clear surface: the scroll page paints nothing, so a custom wallpaper is
    // visible beside and below the cards. Off restores the old solid sheet.
    boolean clearSurface = true;
    float heroArtFade = 0.26f, heroScrim = 0.55f;
    float libraryStackOffset = 18f, libraryStackLift = 5f, libraryStackTilt = 9f;
    String libraryMotion = "stack";
    int libraryPreviewCount = 10;
    boolean showLibraryRows = true, showLibraryNames = true;
    String heroLayout = "center";
    float cardOpacity = 1f, cardBorder = 0f, cardElevation = 0f, wallVeil = 0.40f;
    int libraryColumns = 3, gridColumns = 3;
    boolean showHero = true, showResume = true, showLibraries = true, showPosterTitles = true;
    String cardStyle = "flat";

    String navStyle = "floating", navOrder = "home,fav,servers,settings";
    boolean navLabels = true;
    float navHeight = 62f, navMargin = 18f, navBottom = 14f, navRadius = 31f;
    float navIconSize = 21f, navIconStroke = 1.65f;
    String homeIcon = "", favIcon = "", serversIcon = "", settingsIcon = "";
    String watchIcon = "";
    String homeLabel = "首页", favLabel = "收藏", serversLabel = "服务器", settingsLabel = "设置";
    String watchLabel = "观看";

    boolean animations = true, haptic = true;
    /*
     * There is deliberately no "flat rails" switch here.
     *
     * rotationY / cameraDistance / per-card translationZ were once made optional to chase home
     * page stutter. Measurement later showed the bill was the glass shader's fwidth(), not the
     * 3D transforms, and the flat variant only made the deck look like paper cut-outs. The
     * motion is not configurable: it is what the layout is designed around.
     */
    float animationSpeed = 1f, flipDuration = 520f, flipStagger = 38f, flipLight = 0.85f;
    String heroTransition = "slide";
    boolean playerCustomFont = true;
    float subtitleSize = 17f, subtitleWeight = 500f, subtitleBottom = 76f, playerBarOpacity = 0.8f;
    int subtitleText = 0xFFFFFFFF, subtitleBackground = 0;
}
