using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using Microsoft.Win32;
using NovaPilot.Core;
using NovaPilot.Services;

namespace NovaPilot.Views;

public partial class AssetsView : UserControl
{
    private AppController? _controller;
    private bool _loadedOnce;
    private string? _selectedId;
    private bool _isCreating;
    private AssetKind _draftKind = AssetKind.Text;
    private string _pendingImageSource = "";
    private string _originalImagePath = "";
    private bool _loadingEditor;

    public AssetsView()
    {
        InitializeComponent();
        Loaded += OnLoaded;
        ContentBox.MaxLength = AssetItem.MaxContentLength;
        ImageNoteBox.MaxLength = AssetItem.MaxContentLength;
    }

    public void Attach(AppController controller)
    {
        if (_controller != null) return;
        _controller = controller;
        _controller.AssetsChanged += OnAssetsChanged;
    }

    private void OnLoaded(object sender, RoutedEventArgs e)
    {
        if (_controller == null || _loadedOnce) return;
        _loadedOnce = true;
        RefreshAll();
    }

    public void RefreshAll()
    {
        if (_controller == null) return;
        AssetCountText.Text = $"{_controller.Assets.Count} 项资源";
        if (_isCreating)
        {
            RenderList();
            return;
        }
        if (_selectedId == null || !_controller.Assets.Any(a => a.Id == _selectedId))
        {
            if (_controller.Assets.Count > 0) SelectAsset(_controller.Assets[0].Id);
            else ShowEmptyEditor();
        }
        else
        {
            RenderList();
        }
    }

    private void OnAssetsChanged()
    {
        if (!Dispatcher.CheckAccess())
        {
            Dispatcher.BeginInvoke(new Action(OnAssetsChanged));
            return;
        }
        if (_controller == null) return;
        AssetCountText.Text = $"{_controller.Assets.Count} 项资源";
        if (!_isCreating && (_selectedId == null || !_controller.Assets.Any(a => a.Id == _selectedId)))
        {
            _selectedId = null;
            RefreshAll();
            return;
        }
        RenderList();
    }

    private void ShowEmptyEditor()
    {
        _selectedId = null;
        _isCreating = false;
        _loadingEditor = true;
        EmptyEditorPanel.Visibility = Visibility.Visible;
        EditorRoot.Visibility = Visibility.Collapsed;
        _loadingEditor = false;
        RenderList();
    }

    private void ShowEditor()
    {
        EmptyEditorPanel.Visibility = Visibility.Collapsed;
        EditorRoot.Visibility = Visibility.Visible;
        EditorScroll.ScrollToTop();
    }

    private void SelectAsset(string id)
    {
        if (_controller == null) return;
        var asset = _controller.Assets.FirstOrDefault(a => a.Id == id);
        if (asset == null) { ShowEmptyEditor(); return; }
        _selectedId = asset.Id;
        _isCreating = false;
        _loadingEditor = true;
        try
        {
            _draftKind = asset.Kind;
            NameBox.Text = asset.Name;
            CategoryBox.Text = asset.Category;
            if (asset.Kind == AssetKind.Image)
            {
                _pendingImageSource = asset.ImagePath;
                _originalImagePath = asset.ImagePath;
                ContentBox.Text = "";
                ImageNoteBox.Text = asset.Content;
                ImagePathBox.Text = asset.ImagePath;
                LoadPreview(asset.ImagePath);
            }
            else
            {
                _pendingImageSource = "";
                _originalImagePath = "";
                ContentBox.Text = asset.Content;
                ImageNoteBox.Text = "";
                ImagePathBox.Text = "";
                ClearPreview();
            }
            UpdateKindUi();
            EditorTitle.Text = "编辑资源";
            EditorSubtitle.Text = $"最后更新：{asset.UpdatedAt.LocalDateTime:yyyy-MM-dd HH:mm} · 对话里输入 @{asset.Name} 即可引用";
            DeleteButton.Visibility = Visibility.Visible;
            SavedHintText.Text = "";
            ClearValidation();
        }
        finally
        {
            _loadingEditor = false;
        }
        UpdateContentCount();
        ShowEditor();
        RenderList();
    }

    private void StartNew(AssetKind kind)
    {
        _selectedId = null;
        _isCreating = true;
        _draftKind = kind;
        _pendingImageSource = "";
        _originalImagePath = "";
        _loadingEditor = true;
        try
        {
            NameBox.Text = "";
            CategoryBox.Text = "";
            ContentBox.Text = "";
            ImageNoteBox.Text = "";
            ImagePathBox.Text = "";
            ClearPreview();
            UpdateKindUi();
            EditorTitle.Text = kind == AssetKind.Text ? "新建文本资源" : "新建图片资源";
            EditorSubtitle.Text = "资源保存后即可在对话里用 @名称 引用";
            DeleteButton.Visibility = Visibility.Collapsed;
            SavedHintText.Text = "";
            ClearValidation();
        }
        finally
        {
            _loadingEditor = false;
        }
        UpdateContentCount();
        ShowEditor();
        RenderList();
        NameBox.Focus();
    }

    private void UpdateKindUi()
    {
        var isText = _draftKind == AssetKind.Text;
        TextEditorPanel.Visibility = isText ? Visibility.Visible : Visibility.Collapsed;
        ImageEditorPanel.Visibility = isText ? Visibility.Collapsed : Visibility.Visible;
        KindBadgeText.Text = isText ? "文本资源" : "图片素材";
        KindBadge.Background = isText
            ? new SolidColorBrush(Color.FromArgb(28, 63, 233, 255))
            : new SolidColorBrush(Color.FromArgb(30, 139, 123, 255));
        KindBadgeText.Foreground = isText
            ? (Brush)FindResource("AccentBrush")
            : new SolidColorBrush(Color.FromRgb(190, 180, 255));
    }

    private void ClearPreview()
    {
        PreviewImage.Source = null;
        PreviewPlaceholder.Text = "尚未选择图片";
        PreviewPlaceholder.Visibility = Visibility.Visible;
    }

    private void LoadPreview(string path)
    {
        try
        {
            if (string.IsNullOrWhiteSpace(path) || !File.Exists(path)) { ClearPreview(); return; }
            var bmp = new BitmapImage();
            bmp.BeginInit();
            bmp.CacheOption = BitmapCacheOption.OnLoad;
            bmp.CreateOptions = BitmapCreateOptions.IgnoreImageCache;
            bmp.DecodePixelWidth = 480;
            bmp.UriSource = new Uri(Path.GetFullPath(path));
            bmp.EndInit();
            bmp.Freeze();
            PreviewImage.Source = bmp;
            PreviewPlaceholder.Visibility = Visibility.Collapsed;
        }
        catch
        {
            PreviewImage.Source = null;
            PreviewPlaceholder.Text = "无法预览这张图片";
            PreviewPlaceholder.Visibility = Visibility.Visible;
        }
    }

    private void RenderList()
    {
        if (_controller == null) return;
        ResourcesPanel.Children.Clear();
        var query = (SearchBox.Text ?? "").Trim();
        var list = _controller.Assets
            .Where(a => query.Length == 0
                        || a.Name.Contains(query, StringComparison.OrdinalIgnoreCase)
                        || a.Category.Contains(query, StringComparison.OrdinalIgnoreCase)
                        || a.Content.Contains(query, StringComparison.OrdinalIgnoreCase))
            .ToList();
        AssetCountText.Text = query.Length == 0
            ? $"{_controller.Assets.Count} 项资源"
            : $"{list.Count} / {_controller.Assets.Count} 项";
        SearchPlaceholder.Visibility = query.Length == 0 && string.IsNullOrEmpty(SearchBox.Text) ? Visibility.Visible : Visibility.Collapsed;
        if (list.Count == 0)
        {
            EmptyListText.Text = _controller.Assets.Count == 0
                ? "还没有资源。点上方「文本」或「图片」新建一项；之后在对话输入框点「引用资源」或输入 @名称 即可引用。"
                : "没有找到匹配的资源，换个关键词试试。";
            EmptyListText.Visibility = Visibility.Visible;
            return;
        }
        EmptyListText.Visibility = Visibility.Collapsed;

        foreach (var asset in list)
        {
            var selected = asset.Id == _selectedId;
            var card = new Border
            {
                CornerRadius = new CornerRadius(10),
                Padding = new Thickness(10, 9, 10, 9),
                Margin = new Thickness(0, 0, 0, 6),
                Background = selected
                    ? new SolidColorBrush(Color.FromArgb(44, 63, 233, 255))
                    : new SolidColorBrush(Color.FromArgb(14, 255, 255, 255)),
                BorderBrush = selected ? (Brush)FindResource("AccentBrush") : new SolidColorBrush(Color.FromArgb(24, 255, 255, 255)),
                BorderThickness = new Thickness(1),
                Cursor = Cursors.Hand,
                Tag = asset.Id
            };
            var stack = new StackPanel();
            var header = new Grid();
            header.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            header.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            var name = new TextBlock
            {
                Text = asset.Name,
                FontSize = 13,
                FontWeight = FontWeights.SemiBold,
                TextTrimming = TextTrimming.CharacterEllipsis,
                VerticalAlignment = VerticalAlignment.Center
            };
            Grid.SetColumn(name, 0);
            header.Children.Add(name);
            var isImage = asset.Kind == AssetKind.Image;
            var pill = new Border
            {
                CornerRadius = new CornerRadius(7),
                Padding = new Thickness(6, 2, 6, 2),
                Background = isImage ? new SolidColorBrush(Color.FromArgb(34, 139, 123, 255)) : new SolidColorBrush(Color.FromArgb(30, 63, 233, 255)),
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(6, 0, 0, 0),
                Child = new TextBlock
                {
                    Text = isImage ? "图片" : "文本",
                    FontSize = 10,
                    Foreground = isImage ? new SolidColorBrush(Color.FromRgb(192, 182, 255)) : (Brush)FindResource("AccentBrush")
                }
            };
            Grid.SetColumn(pill, 1);
            header.Children.Add(pill);
            stack.Children.Add(header);

            var meta = asset.DisplayMeta;
            stack.Children.Add(new TextBlock
            {
                Text = meta,
                FontSize = 10.5,
                Foreground = (Brush)FindResource("MutedBrush"),
                Margin = new Thickness(0, 3, 0, 0),
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            stack.Children.Add(new TextBlock
            {
                Text = asset.Preview(52),
                FontSize = 11.5,
                Foreground = (Brush)FindResource("SubTextBrush"),
                Margin = new Thickness(0, 3, 0, 0),
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            card.Child = stack;
            card.MouseLeftButtonDown += (_, e) =>
            {
                e.Handled = true;
                if (asset.Id != _selectedId || _isCreating) SelectAsset(asset.Id);
            };
            ResourcesPanel.Children.Add(card);
        }
    }

    private void SearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (!IsLoaded) return;
        RenderList();
    }

    private void NewText_Click(object sender, RoutedEventArgs e) => StartNew(AssetKind.Text);
    private void NewImage_Click(object sender, RoutedEventArgs e) => StartNew(AssetKind.Image);

    private void EditorField_Changed(object sender, TextChangedEventArgs e)
    {
        if (_loadingEditor) return;
        UpdateContentCount();
        if (SavedHintText.Text == "已保存") SavedHintText.Text = "";
        ClearValidation();
    }

    private void UpdateContentCount()
    {
        if (ContentCountText != null) ContentCountText.Text = $"{ContentBox.Text.Length} / {AssetItem.MaxContentLength}";
    }

    private void ChooseImage_Click(object sender, RoutedEventArgs e)
    {
        var dlg = new OpenFileDialog
        {
            Title = "选择图片素材",
            Filter = "图片文件|*.png;*.jpg;*.jpeg;*.webp;*.bmp;*.gif|所有文件|*.*",
            Multiselect = false,
            CheckFileExists = true
        };
        if (dlg.ShowDialog() != true) return;
        if (!ImageSupport.TryLoad(dlg.FileName, out _, out var error))
        {
            ShowValidation("无法使用这张图片：" + error);
            return;
        }
        _pendingImageSource = dlg.FileName;
        ImagePathBox.Text = dlg.FileName;
        LoadPreview(dlg.FileName);
        ClearValidation();
        SavedHintText.Text = "图片已选择，记得点「保存资源」";
    }

    private void Save_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null) return;
        ClearValidation();
        if (_controller.IsTaskActive)
        {
            ShowValidation("任务执行中，暂时不能修改资源库，请等任务结束后再保存。");
            return;
        }
        var name = NameBox.Text.Trim();
        if (name.Length == 0)
        {
            ShowValidation("请填写资源名称");
            NameBox.Focus();
            return;
        }
        var existing = _selectedId == null ? null : _controller.Assets.FirstOrDefault(a => a.Id == _selectedId);
        string imagePath = "";
        string content;
        string? importedPath = null;
        if (_draftKind == AssetKind.Text)
        {
            content = ContentBox.Text.Trim();
            if (content.Length == 0)
            {
                ShowValidation("请填写资源内容（文本资料不能为空）");
                ContentBox.Focus();
                return;
            }
        }
        else
        {
            if (string.IsNullOrWhiteSpace(_pendingImageSource) || !File.Exists(_pendingImageSource))
            {
                ShowValidation("请先选择一张图片");
                return;
            }
            imagePath = _pendingImageSource;
            var unchanged = existing is { Kind: AssetKind.Image }
                            && string.Equals(existing.ImagePath, imagePath, StringComparison.OrdinalIgnoreCase);
            if (!unchanged)
            {
                importedPath = _controller.ImportAssetImage(imagePath, out var importError);
                if (importedPath == null)
                {
                    ShowValidation(importError);
                    return;
                }
                imagePath = importedPath;
            }
            content = ImageNoteBox.Text.Trim();
        }

        var draft = new AssetItem
        {
            Id = _selectedId ?? Guid.NewGuid().ToString("N"),
            Name = name,
            Category = CategoryBox.Text.Trim(),
            Kind = _draftKind,
            Content = content,
            ImagePath = imagePath
        };
        if (!_controller.SaveAsset(draft, out var saveError))
        {
            if (importedPath != null) TryDeleteFile(importedPath);
            ShowValidation(saveError);
            return;
        }
        if (importedPath != null && existing != null && existing.Kind == AssetKind.Image)
        {
            TryDeleteOldAssetImage(existing.ImagePath, importedPath);
        }
        _selectedId = draft.Id;
        _isCreating = false;
        _pendingImageSource = imagePath;
        _originalImagePath = imagePath;
        SelectAsset(draft.Id);
        SavedHintText.Text = "已保存";
        _controller.Toast($"已保存资源「{name}」，对话中输入 @{name} 即可引用");
    }

    private void Delete_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || _selectedId == null) return;
        var asset = _controller.Assets.FirstOrDefault(a => a.Id == _selectedId);
        if (asset == null) { ShowEmptyEditor(); return; }
        var confirm = MessageBox.Show(
            $"确定删除资源「{asset.Name}」吗？\n删除后对话中的 @{asset.Name} 引用将无法读取该资源。",
            "删除资源",
            MessageBoxButton.YesNo,
            MessageBoxImage.Question);
        if (confirm != MessageBoxResult.Yes) return;
        if (_controller.DeleteAsset(asset.Id))
        {
            _selectedId = null;
            _isCreating = false;
            RefreshAll();
        }
    }

    private void TryDeleteOldAssetImage(string oldPath, string newPath)
    {
        if (string.IsNullOrWhiteSpace(oldPath)) return;
        if (string.Equals(oldPath, newPath, StringComparison.OrdinalIgnoreCase)) return;
        if (_controller == null) return;
        try
        {
            var assetsRoot = Path.GetFullPath(Path.Combine(_controller.DataDirectory, "assets")).TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar;
            var full = Path.GetFullPath(oldPath);
            if (full.StartsWith(assetsRoot, StringComparison.OrdinalIgnoreCase)) TryDeleteFile(full);
        }
        catch { }
    }

    private static void TryDeleteFile(string path)
    {
        try { if (File.Exists(path)) File.Delete(path); } catch { }
    }

    private void ShowValidation(string message)
    {
        ValidationText.Text = message;
        ValidationText.Visibility = Visibility.Visible;
    }

    private void ClearValidation()
    {
        ValidationText.Text = "";
        ValidationText.Visibility = Visibility.Collapsed;
    }
}