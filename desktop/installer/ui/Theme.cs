using System.Windows;
using System.Windows.Media;
using Microsoft.Win32;

namespace MobWriter.Installer
{
    /// <summary>深浅两套颜色，取自应用 Theme.kt 的默认配色（朱砂 #8E3B32 与纸色）。</summary>
    internal static class Theme
    {
        public static bool SystemIsDark
        {
            get
            {
                using (var key = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize"))
                    return key?.GetValue("AppsUseLightTheme") is int light && light == 0;
            }
        }

        public static void Apply(ResourceDictionary resources, bool dark)
        {
            void Set(string key, string light, string night) =>
                resources[key] = Frozen((Color)ColorConverter.ConvertFromString(dark ? night : light));

            Set("Surface", "#F5F2EE", "#292724");
            Set("Card", "#FFFFFF", "#33302E");
            Set("Edge", "#1A1F1E1B", "#29F5F4EE");
            Set("Text", "#1F1E1B", "#F5F4EE");
            Set("Subtle", "#8C1F1E1B", "#8CF5F4EE");
            Set("Faint", "#4D1F1E1B", "#4DF5F4EE");
            Set("Primary", "#8E3B32", "#C1938E");
            Set("PrimaryHover", "#7F342C", "#CBA29E");
            Set("PrimaryPressed", "#702E27", "#AF847F");
            Set("OnPrimary", "#FFF8F2", "#FFF8F2");
            Set("Hover", "#0D1F1E1B", "#14F5F4EE");
            Set("Track", "#EAE4DE", "#3E3A37");
            Set("Danger", "#B3261E", "#F2958C");
            resources["ShadowOpacity"] = dark ? 0.5 : 0.16;
        }

        private static Brush Frozen(Color color)
        {
            var brush = new SolidColorBrush(color);
            brush.Freeze();
            return brush;
        }
    }
}
