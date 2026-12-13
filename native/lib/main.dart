import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

const _ch = MethodChannel('aljesi/ctrl');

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

  Future<void> _run() async {
    if (_shizuku != 'ok') {
      await _ch.invokeMethod('askShizuku');
      return;
    }
    if (!_overlay) {
      await _ch.invokeMethod('askOverlay');
      return;
    }
    await _ch.invokeMethod('start');
    await Future.delayed(const Duration(milliseconds: 600));
    await _ch.invokeMethod('game');
  }

  Future<void> _sync() async {
    if (_syncing) return;
    setState(() => _syncing = true);
    String r = 'fail';
    try {
      r = await _ch.invokeMethod<String>('sync') ?? 'fail';
    } catch (_) {}
    if (!mounted) return;
    setState(() => _syncing = false);
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(r == 'ok'
            ? 'تمت مزامنة إعدادات الجهاز ✅'
            : 'فشلت المزامنة — تحقق من الشبكة ⚠️'),
        backgroundColor: r == 'ok' ? const Color(0xFF1B5E20) : const Color(0xFF7F1D1D),
      ),
    );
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
                  const SizedBox(height: 8),
                  const Text('ALJESI',
                      textAlign: TextAlign.center,
                      style: TextStyle(
                          fontSize: 34,
                          letterSpacing: 6,
                          fontWeight: FontWeight.w900,
                          color: Color(0xFFFF1E1E))),
                  const Text('FREE FIRE PANEL',
                      textAlign: TextAlign.center,
                      style: TextStyle(letterSpacing: 3, color: Colors.white54, fontSize: 11)),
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
                        _shizuku == 'ok' && _overlay ? 'تشغيل اللوحة 💀' : 'منح الصلاحيات',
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
