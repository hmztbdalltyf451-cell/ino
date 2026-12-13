import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

const ch = MethodChannel('aljesi/main');

void main() => runApp(const App());

class App extends StatelessWidget {
  const App({super.key});
  @override
  Widget build(BuildContext c) => MaterialApp(
        debugShowCheckedModeBanner: false,
        theme: ThemeData.dark(useMaterial3: true).copyWith(
            scaffoldBackgroundColor: const Color(0xFF120308)),
        home: const Home(),
      );
}

class Home extends StatefulWidget {
  const Home({super.key});
  @override
  State<Home> createState() => _HomeState();
}

class _HomeState extends State<Home> {
  String st = 'جاهز';
  @override
  void init() { super.initState(); _check(); }

  Future<void> _check() async {
    final m = await ch.invokeMethod('check') as Map;
    setState(() => st = 'الطبقة: ${m['overlay'] == true ? "✅" : "❌"}   شيزوكو: ${m['shizuku'] == true ? "✅" : "❌"}');
  }

  Widget b(String t, VoidCallback f) => Padding(
        padding: const EdgeInsets.only(bottom: 10),
        child: SizedBox(
          width: double.infinity,
          child: FilledButton(
            style: FilledButton.styleFrom(
                backgroundColor: const Color(0xFF5A0E22),
                side: const BorderSide(color: Color(0xFFC08A3E)),
                padding: const EdgeInsets.symmetric(vertical: 16)),
            onPressed: f,
            child: Text(t, style: const TextStyle(color: Colors.white)),
          ),
        ),
      );

  @override
  Widget build(BuildContext c) => Scaffold(
        body: SafeArea(
          child: Padding(
            padding: const EdgeInsets.all(18),
            child: Column(mainAxisAlignment: MainAxisAlignment.center, children: [
              const Text('𝑨𝑳𝑱𝑬𝑺𝑰',
                  style: TextStyle(fontSize: 34, color: Color(0xFFE8C36A))),
              const SizedBox(height: 6),
              const Text('🔥 الجيسي لديك لا خوف عليك 💀',
                  style: TextStyle(color: Color(0xFFFF5C7A))),
              const SizedBox(height: 24),
              b('1. صلاحية العرض فوق التطبيقات', () => ch.invokeMethod('overlay')),
              b('2. صلاحية تصوير الشاشة', () => ch.invokeMethod('capture')),
              b('3. تفعيل شيزوكو', () => ch.invokeMethod('shizuku')),
              b('4. تشغيل اللوحة', () => ch.invokeMethod('panel')),
              TextButton(onPressed: _check, child: const Text('تحديث الحالة')),
              Text(st, style: const TextStyle(color: Colors.white70)),
            ]),
          ),
        ),
      );
}
