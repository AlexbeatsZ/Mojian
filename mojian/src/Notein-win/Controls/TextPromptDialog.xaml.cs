using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;

namespace Notein_win.Controls;

internal partial class TextPromptDialog : Window
{
    internal string Value => Input.Text;

    internal TextPromptDialog(string title, string label, string? initial, bool multiline, string confirmation, bool destructive)
    {
        InitializeComponent();
        Title = Heading.Text = title;
        Description.Text = label;
        Confirm.Content = confirmation;
        if (initial == null)
        {
            Input.Visibility = Visibility.Collapsed;
            Confirm.IsDefault = false;
            Cancel.IsDefault = true;
            if (destructive) Confirm.SetResourceReference(StyleProperty, "MaterialDestructiveAction");
            Loaded += (_, _) => Cancel.Focus();
            return;
        }

        Input.Text = initial;
        if (multiline)
        {
            Width = 620;
            Input.Height = Math.Clamp(SystemParameters.WorkArea.Height - 216, 100, 270);
            Input.AcceptsReturn = true;
            Input.AcceptsTab = true;
            Input.VerticalContentAlignment = VerticalAlignment.Top;
            Input.HorizontalScrollBarVisibility = ScrollBarVisibility.Auto;
            Input.VerticalScrollBarVisibility = ScrollBarVisibility.Auto;
            Input.FontFamily = new FontFamily("Cascadia Mono, Consolas");
        }
        Loaded += (_, _) =>
        {
            Input.Focus();
            if (!multiline) Input.SelectAll();
        };
    }

    private void OnConfirm(object sender, RoutedEventArgs e) => DialogResult = true;
}
