# Ubuntu Box

Android অ্যাপ: ফোনে Ubuntu (22.04 / 24.04) চালায় — টার্মিনাল বা XFCE ডেস্কটপ (VNC)।

| মোড | কখন | কীভাবে |
|---|---|---|
| **Auto** (ডিফল্ট) | ইনস্টলের সময় `su` চেক | root পেলে **chroot**, না পেলে **proot** |
| **Root (chroot)** | অ্যাপ থেকে নিজে বেছে নিলে (নিশ্চিতকরণ ডায়ালগসহ) | Magisk / KernelSU / APatch — যেকোনো `su` প্রদানকারী |
| **No-root (proot)** | root ছাড়া | অ্যাপের নিজস্ব ফোল্ডারে, ধীর কিন্তু সবচেয়ে নিরাপদ |

## বিল্ড
1. GitHub-এ নতুন repo বানিয়ে এই ফোল্ডারের সব ফাইল push করুন → **Actions → Build APK** চলবে → `UbuntuBox-debug-apk` artifact ডাউনলোড করুন।
2. অথবা লোকালি: `bash scripts/fetch-proot.sh` তারপর Android Studio-তে খুলে Run।
   (`fetch-proot.sh` ব্যর্থ হলে নিজের static proot বাইনারি `app/src/main/jniLibs/arm64-v8a/libproot.so` (+ `libproot-loader.so`) নামে রাখুন।)

## "ফোনের ক্ষতি করবে না" — কী কী সুরক্ষা আছে
- chroot-এ আসল `/dev` bind হয় না; আলাদা tmpfs `/dev` (শুধু null, zero, random, urandom, tty, pts)। ভেতরে `rm -rf /` চালালেও আসল `/dev` নষ্ট হবে না।
- `/proc` ও `/sys` read-only mount।
- ফোনের স্টোরেজ ডিফল্টে শেয়ার হয় না (চেকবক্স ঝুঁকি-সতর্কতাসহ)।
- Ubuntu শুধু `/data/local/ubuntu-box/<ver>` (root) বা অ্যাপের private ফোল্ডারে (proot) থাকে। root স্ক্রিপ্ট এর বাইরের পাথে কাজ করতে অস্বীকার করে।
- মোছার আগে সব mount খুলে যাচাই; একটিও বাকি থাকলে **কিছুই মোছে না**। proot-এ symlink অনুসরণ না করে মোছা হয়।
- kernel, boot, /system, SELinux — কিছুই বদলায় না। Ubuntu ইমেজ SHA256 যাচাই করা।
- রিবুটে সব mount আপনাআপনি চলে যায়।

> 100% ঝুঁকিমুক্ত বলা যায় না: root-chroot-এ আপনি root হিসেবে কমান্ড চালান, আর স্টোরেজ শেয়ার চালু করলে সেখানের ফাইলও মোছা সম্ভব।

## সীমাবদ্ধতা
- টার্মিনাল লাইন-ভিত্তিক (pty সহ); `vim`/`htop` এর মতো full-screen অ্যাপ ঠিকঠাক দেখাবে না। এগুলোর জন্য XFCE ডেস্কটপ ব্যবহার করুন।
- ডেস্কটপ দেখতে আলাদা VNC viewer অ্যাপ (bVNC, RealVNC) লাগবে; অ্যাপ `vnc://127.0.0.1:5901` খুলে দেয়।
- কিছু kernel-এ devpts `newinstance` সাপোর্ট করে না — স্ক্রিপ্ট ফলব্যাক করে, তবে টার্মিনাল সীমিত হতে পারে।
- proot লাইসেন্স GPLv2।
