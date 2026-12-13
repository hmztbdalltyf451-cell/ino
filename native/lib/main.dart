import 'dart:async';
import 'dart:convert';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'api.dart';

const _ch = MethodChannel('aljesi/ctrl');
const _keys = [
  'fire_x', 'fire_y', 'recoil_px', 'cooldown', 'frame_ms',
  'gain', 'max_step', 'aim_cool', 'aim_mode', 'esp_scale', 'scope_on',
];

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const AljesiApp());
}

class AljesiApp extends StatelessWidget {
  const AljesiApp({super.key});
  @override
  Widget build(BuildContext c) => MaterialApp(
        debugShowCheckedModeBanner: false,
        theme: ThemeData.dark(useMaterial3: true),
        home: const Home(),
      );
}

class Home extends StatefulWidget {
  const Home({super.key});
  @override
  State<Home> createState() => _HomeState();
}

class _HomeState extends State<Home> {
  String _shizuku = '?';
  bool _overlay = false;
  String _device = '...';
  bool _syncing = false;
  Timer? _t;

  @override
  void initState() {
    super.initState();
    _refresh();
    _loadDevice();
    _t = Timer.periodic(const Duration(seconds: 2), (_) => _refresh());
  }

  @override
  void dispose() {
    _t?.cancel();
    super.dispose();
  }

  Future<void> _loadDevice() async {
    try {
      final d = await _ch.invokeMethod<String>('device') ?? 'unknown';
      if (mounted) setState(() => _device = d);
    } catch (_) {}
  }

  Future<void> _refresh() async {
    try {
      final s = await _ch.invokeMethod<String>('status') ?? 'off';
      final o = await _ch.invokeMethod<bool>('hasOverlay') ?? false;
      if (mounted) setState(() { _shizuku = s; _overlay = o; });
    } catch (_) {}
  }

  Future<void> _pullAndApply() async {
    try {
      final cfg = await BridgeApi.config(_device);
      final vals = {for (final k in _keys) k: cfg[k]};
      final j = jsonEncode(vals);
      await _ch.invokeMethod('applyConfig', {'json': j});
      await _ch.invokeMethod('saveConfig', {'json': j});
    } catch (_) {}
  }

  Future<void> _run() async {
    if (_shizuku != 'ok') {
      await _ch.invokeMethod('askShizuku');
      return;
    }
    if (!_overlay) {
      await _ch.invokeMethod('askOverlay');
      return;
    }
    await _pullAndApply();
    await _ch.invokeMethod('start');
    await Future.delayed(const Duration(milliseconds: 600));
    await _ch.invokeMethod('game');
  }

  Future<void> _sync() async {
    if (_syncing) return;
    setState(() => _syncing = true);
    String r = 'fail';
    try {
      await _pullAndApply();
      r = await _ch.invokeMethod<String>('sync') ?? 'fail';
    } catch (_) {}
    if (!mounted) return;
    setState(() => _syncing = false);
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(r == 'ok' ? 'تمت مزامنة إعدادات الجهاز' : 'فشلت المزامنة — تحقق من الشبكة'),
        backgroundColor: r == 'ok' ? const Color(0xFF1B5E20) : const Color(0xFF7F1D1D),
      ),
    );
  }

  Future<void> _settings() async {
    final saved = await Navigator.of(context).push<bool>(
      MaterialPageRoute(builder: (_) => SettingsPage(device: _device)),
    );
    if (saved == true && mounted) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('تم حفظ البروفايل'), backgroundColor: Color(0xFF1B5E20)),
      );
    }
  }

  String get _shizukuText => switch (_shizuku) {
        'ok' => 'متصل',
        'ask' => 'بانتظار الموافقة',
        _ => 'غير متصل',
      };

  Color get _shizukuColor => switch (_shizuku) {
        'ok' => const Color(0xFF35D07F),
        'ask' => const Color(0xFFFFC107),
        _ => const Color(0xFFFF3B30),
      };

  @override
  Widget build(BuildContext c) {
    return Scaffold(
      body: Stack(
        fit: StackFit.expand,
        children: [
          Image.asset('assets/jesi.jpg', fit: BoxFit.cover),
          Container(color: const Color(0xD9000000)),
          SafeArea(
            child: Padding(
              padding: const EdgeInsets.all(20),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Row(
                    children: [
                      const Expanded(
                        child: Column(
                          children: [
                            Text('ALJESI',
                                textAlign: TextAlign.center,
                                style: TextStyle(
                                    fontSize: 34,
                                    letterSpacing: 6,
                                    fontWeight: FontWeight.w900,
                                    color: Color(0xFFFF1E1E))),
                            Text('FREE FIRE PANEL',
                                textAlign: TextAlign.center,
                                style: TextStyle(letterSpacing: 3, color: Colors.white54, fontSize: 11)),
                          ],
                        ),
                      ),
                      IconButton(
                        onPressed: _settings,
                        icon: const Icon(Icons.tune, color: Color(0xFFFF6B6B)),
                        tooltip: 'الإعدادات',
                      ),
                    ],
                  ),
                  const Spacer(),
                  _card(
                    child: Row(
                      children: [
                        Container(width: 10, height: 10,
                            decoration: BoxDecoration(color: _shizukuColor, shape: BoxShape.circle)),
                        const SizedBox(width: 10),
                        const Text('شيزوكو', style: TextStyle(fontSize: 15)),
                        const Spacer(),
                        Text(_shizukuText,
                            style: TextStyle(color: _shizukuColor, fontWeight: FontWeight.bold)),
                      ],
                    ),
                  ),
                  const SizedBox(height: 10),
                  _card(
                    child: Row(
                      children: [
                        Icon(_overlay ? Icons.check_circle : Icons.cancel,
                            size: 18, color: _overlay ? const Color(0xFF35D07F) : const Color(0xFFFF3B30)),
                        const SizedBox(width: 10),
                        const Text('الظهور فوق التطبيقات', style: TextStyle(fontSize: 15)),
                      ],
                    ),
                  ),
                  const SizedBox(height: 10),
                  _card(
                    child: Row(
                      children: [
                        const Icon(Icons.phone_android, size: 18, color: Colors.white54),
                        const SizedBox(width: 10),
                        const Text('بروفايل الجهاز', style: TextStyle(fontSize: 15)),
                        const Spacer(),
                        Flexible(
                          child: Text(_device,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(fontSize: 11, color: Colors.white38)),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(height: 10),
                  OutlinedButton.icon(
                    onPressed: _syncing ? null : _sync,
                    icon: _syncing
                        ? const SizedBox(
                            width: 16, height: 16,
                            child: CircularProgressIndicator(strokeWidth: 2))
                        : const Icon(Icons.sync, size: 18),
                    label: Text(_syncing ? 'جاري المزامنة...' : 'مزامنة إعدادات الجهاز'),
                    style: OutlinedButton.styleFrom(
                      foregroundColor: const Color(0xFFFF6B6B),
                      side: const BorderSide(color: Color(0x66FF1E1E)),
                      padding: const EdgeInsets.symmetric(vertical: 14),
                      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
                    ),
                  ),
                  const SizedBox(height: 22),
                  SizedBox(
                    height: 56,
                    child: FilledButton(
                      onPressed: _run,
                      style: FilledButton.styleFrom(
                        backgroundColor: const Color(0xFFFF1E1E),
                        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
                      ),
                      child: Text(
                        _shizuku == 'ok' && _overlay ? 'تشغيل اللوحة' : 'منح الصلاحيات',
                        style: const TextStyle(fontSize: 17, fontWeight: FontWeight.bold),
                      ),
                    ),
                  ),
                  const SizedBox(height: 10),
                  TextButton(
                    onPressed: () => _ch.invokeMethod('stop'),
                    child: const Text('إيقاف اللوحة', style: TextStyle(color: Colors.white54)),
                  ),
                  const SizedBox(height: 20),
                ],
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _card({required Widget child}) => Container(
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 14),
        decoration: BoxDecoration(
          color: const Color(0x99000000),
          borderRadius: BorderRadius.circular(14),
          border: Border.all(color: const Color(0x33FF1E1E)),
        ),
        child: child,
      );
}

class _F {
  const _F(this.key, this.label, this.min, this.max, this.step, this.dec);
  final String key;
  final String label;
  final double min;
  final double max;
  final double step;
  final int dec;

  String fmt(double v) => v.toStringAsFixed(dec);
}

class SettingsPage extends StatefulWidget {
  const SettingsPage({super.key, required this.device});
  final String device;
  @override
  State<SettingsPage> createState() => _SettingsPageState();
}

class _SettingsPageState extends State<SettingsPage> {
  static const _fields = <_F>[
    _F('fire_x', 'زر الإطلاق X', 0.10, 0.98, 0.01, 2),
    _F('fire_y', 'زر الإطلاق Y', 0.10, 0.98, 0.01, 2),
    _F('recoil_px', 'الارتداد px', 0, 60, 1, 0),
    _F('cooldown', 'كولداون الارتداد ms', 60, 1000, 10, 0),
    _F('frame_ms', 'فريم ms', 40, 300, 5, 0),
    _F('gain', 'قوة السحب', 0.3, 3.0, 0.05, 2),
    _F('max_step', 'أقصى خطوة', 40, 800, 10, 0),
    _F('aim_cool', 'كولداون الهيدشوت ms', 70, 1000, 10, 0),
    _F('aim_mode', 'وضع الهيدشوت (0 إطلاق / 1 دائم)', 0, 1, 1, 0),
    _F('esp_scale', 'طول الهيكل', 0.5, 2.0, 0.05, 2),
    _F('scope_on', 'السكوب الذكي (0 إيقاف / 1 تشغيل)', 0, 1, 1, 0),
  ];

  final Map<String, double> _v = {};
  bool _loading = true;
  bool _busy = false;
  String? _err;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    try {
      final cfg = await BridgeApi.config(widget.device);
      for (final f in _fields) {
        final raw = cfg[f.key];
        final d = raw is num ? raw.toDouble() : f.min;
        _v[f.key] = d.clamp(f.min, f.max).toDouble();
      }
      setState(() => _loading = false);
    } catch (_) {
      setState(() {
        _loading = false;
        _err = 'تعذر جلب الإعدادات من السيرفر';
      });
    }
  }

  Map<String, dynamic> _payload() => {
        for (final f in _fields)
          f.key: f.dec == 0 ? (_v[f.key] ?? f.min).round() : (_v[f.key] ?? f.min),
      };

  Future<bool> _apply(Map<String, dynamic> vals) async {
    final j = jsonEncode(vals);
    try {
      await _ch.invokeMethod('applyConfig', {'json': j});
      await _ch.invokeMethod('saveConfig', {'json': j});
      return true;
    } catch (_) {
      return false;
    }
  }

  Future<void> _save({bool thenRun = false}) async {
    if (_busy) return;
    setState(() => _busy = true);
    final vals = _payload();
    final ok = await BridgeApi.push(widget.device, vals);
    if (ok) await _apply(vals);
    if (!mounted) return;
    setState(() => _busy = false);
    if (!ok) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('فشل الحفظ على السيرفر'), backgroundColor: Color(0xFF7F1D1D)),
      );
      return;
    }
    if (thenRun) {
      await _ch.invokeMethod('start');
      await Future.delayed(const Duration(milliseconds: 500));
      await _ch.invokeMethod('game');
    }
    if (mounted) Navigator.of(context).pop(true);
  }

  @override
  Widget build(BuildContext c) {
    return Scaffold(
      appBar: AppBar(
        title: const Text('إعدادات البروفايل'),
        backgroundColor: const Color(0xFF0B0B0D),
        actions: [
          IconButton(
            onPressed: _loading || _busy ? null : () => _save(),
            icon: _busy
                ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                : const Icon(Icons.save),
          ),
        ],
      ),
      backgroundColor: const Color(0xFF07070A),
      body: SafeArea(
        child: _loading
            ? const Center(child: CircularProgressIndicator())
            : ListView(
                padding: const EdgeInsets.fromLTRB(18, 12, 18, 24),
                children: [
                  if (_err != null)
                    Padding(
                      padding: const EdgeInsets.only(bottom: 10),
                      child: Text(_err!,
                          style: const TextStyle(color: Color(0xFFFF6B6B), fontSize: 12)),
                    ),
                  const Text('الجهاز: ${widget.device}',
                      style: TextStyle(color: Colors.white38, fontSize: 11)),
                  const SizedBox(height: 14),
                  for (final f in _fields) _row(f),
                  const SizedBox(height: 12),
                  SizedBox(
                    height: 52,
                    child: FilledButton(
                      onPressed: _busy ? null : () => _save(thenRun: true),
                      style: FilledButton.styleFrom(
                        backgroundColor: const Color(0xFFFF1E1E),
                        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
                      ),
                      child: const Text('حفظ وتشغيل اللوحة',
                          style: TextStyle(fontWeight: FontWeight.bold)),
                    ),
                  ),
                ],
              ),
      ),
    );
  }

  Widget _row(_F f) {
    final val = _v[f.key] ?? f.min;
    return Padding(
      padding: const EdgeInsets.only(bottom: 4),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Text(f.label, style: const TextStyle(fontSize: 13, color: Colors.white70)),
              const Spacer(),
              Text(f.fmt(val),
                  style: const TextStyle(
                      fontSize: 13, fontWeight: FontWeight.bold, color: Color(0xFFFF6B6B))),
            ],
          ),
          Slider(
            value: val,
            min: f.min,
            max: f.max,
            divisions: ((f.max - f.min) / f.step).round(),
            activeColor: const Color(0xFFFF1E1E),
            onChanged: (x) => setState(() {
              _v[f.key] = f.dec == 0 ? x.roundToDouble() : double.parse(x.toStringAsFixed(2));
            }),
          ),
        ],
      ),
    );
  }
}
