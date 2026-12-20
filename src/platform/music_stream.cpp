#include "platform/music_stream.hpp"
#include "enhancements/music_wav.hpp"
#include "enhancements/music_flac.hpp"
#include "system/perf.hpp"
#include <algorithm>
#include <cstring>
#if defined(OR2_ANDROID)
#include "stb_vorbis.h"
#elif defined(OR2_HAVE_VORBIS)
#include <vorbis/vorbisfile.h>
#endif

namespace outrun::platform {
namespace {
// PC table 771AD8 (names as the EXE spells them; the retail SD tree is
// case-insensitive).
constexpr const char* Tracks771ad8[MusicTrackCount]{
    "01_Splash_wave.ogg","02_Magical_Sound_Shower.ogg","03_Passing_Breeze.ogg","04_Risky_Ride.ogg","05_Shiny_World.ogg",
    "06_Night_Flight.ogg","07_Life_was_a_Bore.ogg","08_Radiation.ogg","09_Night_Bird.ogg","10_Splash_wave_1986.ogg",
    "11_Magical_Sound_Shower_1986.ogg","12_Passing_Breeze_1986.ogg","13_Shake_the_Street_1989.ogg","14_Rush_a_Difficulty_1989.ogg",
    "15_Who_are_You_1989.ogg","16_Keep_Your_Heart_1989.ogg","17_Splash_Wave_EuroMix.ogg","18_Magical_Sound_Shower_EuroMix.ogg",
    "19_Passing_Breeze_EuroMix.ogg","20_Risky_Ride_Guitar_Mix.ogg","21_Shake_the_Street_ARRANGED.ogg","22_Who_are_you_ARRANGED.ogg",
    "23_Rush_a_difficulty_ARRANGED.ogg","24_Keep_your_Heart_ ARRANGED.ogg","25_Shiny_World_prototype.ogg","26_Night_Flight_prototype.ogg",
    "27_Life_was_a_Bore_Instrumental.ogg","28_Night_Flight_Instrumental.ogg","LAST_WAVE.ogg","SEGA441.ogg","BEACH_WAVE.ogg",
    "TITLE_PATTERN1.ogg","TITLE_01.ogg","SEL_01_Splash_Wave.ogg","SEL_02_Magical_Sound_Shower.ogg","SEL_03_Passing_Breeze.ogg",
    "SEL_04_Risky_Ride.ogg","SEL_05_Shiny_World.ogg","SEL_06_Night_Flight.ogg","SEL_07_Life_was_a_Bore.ogg","SEL_08_Radiation.ogg",
    "SEL_09_Night_Bird.ogg","SEL_10_Splash_Wave_1986.ogg","SEL_11_Magical_Sound_Shower_1986.ogg","SEL_12_Passing_Breeze_1986.ogg",
    "SEL_13_Shake_the_Street_1989.ogg","SEL_14_Rush_a_Difficulty.ogg","SEL_15_Who_are_You_1989.ogg","SEL_16_Keep_Your_Heart_1989.ogg",
    "SEL_17_Splash_Wave_EuroMix.ogg","SEL_18_Magical_Sound_Shower_EuroMix.ogg","SEL_19_Passing_Breeze_EuroMix.ogg",
    "SEL_20_Risky_Ride_Guitar.ogg","SEL_21_Shake_the_Street_ARRANGED.ogg","SEL_22_Who_are_you_ARRANGED.ogg",
    "SEL_23_Rush_a_Difficulty_ARRANGED.ogg","SEL_24_Keep_your_Heart_ARRANGED.ogg","SEL_25_Shiny_World_Prototype.ogg",
    "SEL_26_Night_Flight_Prototype.ogg","SEL_27_Life_was_a_Bore_Instrumental.ogg","SEL_28_Night_Flight_Instrumental.ogg",
    "OR2ED1.ogg","OR2ED2.ogg","OR2ED3A.ogg","OR2ED3B.ogg","OR2ED4.ogg","OR2ED5.ogg"};
bool fail(std::string& e,const char* m){e=m;return false;}
bool tag_eq(const char* s,std::size_t n,const char* k){
    for(std::size_t i=0;i<n;++i){
        if(!k[i])return false;
        const char a=(s[i]>='a'&&s[i]<='z')?char(s[i]-'a'+'A'):s[i];
        if(a!=k[i])return false;
    }
    return k[n]=='\0';
}
bool parse_u64_tag(const char* s,std::size_t n,std::uint64_t& out){
    if(n==0)return false;
    std::uint64_t v=0;
    for(std::size_t i=0;i<n;++i){
        if(s[i]<'0'||s[i]>'9')return false;
        v=v*10u+std::uint64_t(s[i]-'0');
    }
    out=v;return true;
}
void scan_loop_comment(const char* s,std::uint64_t& start,std::uint64_t& end,std::uint64_t& len,
                       bool& has_start,bool& has_end,bool& has_len){
    if(!s)return;
    const char* eq=std::strchr(s,'=');if(!eq)return;
    const std::size_t kn=std::size_t(eq-s),vn=std::strlen(eq+1);
    std::uint64_t num=0;
    if(tag_eq(s,kn,"LOOPSTART")&&parse_u64_tag(eq+1,vn,num)){start=num;has_start=true;}
    else if(tag_eq(s,kn,"LOOPEND")&&parse_u64_tag(eq+1,vn,num)){end=num;has_end=true;}
    else if(tag_eq(s,kn,"LOOPLENGTH")&&parse_u64_tag(eq+1,vn,num)){len=num;has_len=true;}
}
}
const char* music_track_name_771ad8(unsigned track){return track<MusicTrackCount?Tracks771ad8[track]:nullptr;}

struct MusicStream::Impl {
    std::vector<std::uint8_t> file;
    std::size_t read_at{};
    bool open{},loop{},ended{},has_loop_start{};
    std::uint32_t rate{},channels{};
    std::uint64_t loop_start{},loop_end{},decoded_frames{};
    std::vector<std::int16_t> pending;   // decoded source frames (stereo) not yet consumed
    std::size_t base{};                  // index of pending[0] (frames)
    double position{};                   // source frame position of the next output frame
    // Port: music_wav (enhancements/music_wav.hpp): a RIFF WAVE file instead of Ogg Vorbis.
    bool wav{};enhancements::WavInfo wav_info;std::size_t wav_at{};
    // Port: music_wav, a FLAC file (enhancements/music_flac.hpp).
    bool flac{};enhancements::FlacInfo flac_info;std::size_t flac_at{};
#if defined(OR2_ANDROID)
    stb_vorbis* vb{};
#elif defined(OR2_HAVE_VORBIS)
    OggVorbis_File vf{};
    static std::size_t read(void* p,std::size_t size,std::size_t n,void* user){
        auto& s=*static_cast<Impl*>(user);const std::size_t want=size*n,left=s.file.size()-s.read_at,take=std::min(want,left);
        std::memcpy(p,s.file.data()+s.read_at,take);s.read_at+=take;return size?take/size:0;}
    static int seek(void* user,ogg_int64_t offset,int whence){
        auto& s=*static_cast<Impl*>(user);std::int64_t to=offset;
        if(whence==SEEK_CUR)to+=std::int64_t(s.read_at);else if(whence==SEEK_END)to+=std::int64_t(s.file.size());
        if(to<0||to>std::int64_t(s.file.size()))return -1;s.read_at=std::size_t(to);return 0;}
    static long tell(void* user){return long(static_cast<Impl*>(user)->read_at);}
#endif
    void close(){
#if defined(OR2_ANDROID)
        if(vb){stb_vorbis_close(vb);vb=nullptr;}
#elif defined(OR2_HAVE_VORBIS)
        if(open&&!wav&&!flac)ov_clear(&vf);
#endif
        wav=false;wav_at=0;flac=false;flac_at=0;
        has_loop_start=false;loop_start=0;loop_end=0;decoded_frames=0;
        open=false;ended=false;pending.clear();base=0;position=0;file.clear();read_at=0;
    }
    void set_loop_points(bool has_start,std::uint64_t start,std::uint64_t end,std::uint64_t total_frames){
        if(!has_start||(total_frames>0u&&start>=total_frames)){has_loop_start=false;loop_start=0;loop_end=0;return;}
        has_loop_start=true;loop_start=start;
        loop_end=(end>start)?end:0u;
        if(total_frames>0u&&loop_end>total_frames)loop_end=total_frames;
    }
    // Trim appended frames if loop_end was crossed, returning true when caller should seek to loop_start.
    bool trim_at_loop_end(std::size_t before_samples,std::size_t got_frames){
        if(loop&&has_loop_start&&loop_end>loop_start&&decoded_frames+got_frames>=loop_end){
            const std::uint64_t keep=loop_end-decoded_frames;
            pending.resize(before_samples+std::size_t(keep)*2u);
            return true;
        }
        decoded_frames+=got_frames;
        return false;
    }
    bool seek_flac_loop(){
        flac_at=flac_info.first;decoded_frames=0;
        std::vector<std::int16_t> skip;
        while(decoded_frames<loop_start&&flac_at<flac_info.size){
            skip.clear();
            const std::size_t next=enhancements::music_flac_decode(file,flac_info,flac_at,skip);
            const std::size_t got=skip.size()/2u;
            if(got==0u){if(next==flac_at)return false;flac_at=next;continue;}
            if(decoded_frames+got>loop_start){
                const std::size_t drop=std::size_t(loop_start-decoded_frames);
                pending.insert(pending.end(),skip.begin()+std::ptrdiff_t(drop*2u),skip.end());
                flac_at=next;decoded_frames+=got;
                return true;
            }
            decoded_frames+=got;flac_at=next;
        }
        return true;
    }
};
MusicStream::MusicStream():impl_(new Impl){}
MusicStream::~MusicStream(){impl_->close();}
bool MusicStream::decoder_available(){
#if defined(OR2_HAVE_VORBIS)
    return true;
#else
    return false;
#endif
}
bool MusicStream::open(std::vector<std::uint8_t> file,bool loop,std::string& error){
    auto& s=*impl_;s.close();
    if(enhancements::music_wav_parse(file,s.wav_info)){   // Port: music_wav
        s.file=std::move(file);s.wav=true;s.wav_at=0;s.rate=s.wav_info.rate;s.channels=s.wav_info.channels;
        const std::uint64_t total=s.wav_info.size/(s.wav_info.channels*(s.wav_info.bits/8u));
        s.set_loop_points(s.wav_info.has_loop_start,s.wav_info.loop_start,s.wav_info.loop_end,total);
        s.open=true;s.loop=loop;stats.rate=s.rate;stats.channels=s.channels;++stats.opens;
        return true;
    }
    if(enhancements::music_flac_parse(file,s.flac_info)){   // Port: music_wav, FLAC
        s.file=std::move(file);s.flac=true;s.flac_at=s.flac_info.first;s.rate=s.flac_info.rate;s.channels=s.flac_info.channels;
        s.set_loop_points(s.flac_info.has_loop_start,s.flac_info.loop_start,s.flac_info.loop_end,s.flac_info.samples);
        s.open=true;s.loop=loop;stats.rate=s.rate;stats.channels=s.channels;++stats.opens;
        return true;
    }
#if defined(OR2_ANDROID)
    s.file=std::move(file);s.read_at=0;
    int err=0;
    s.vb=stb_vorbis_open_memory(s.file.data(),int(s.file.size()),&err,nullptr);
    if(!s.vb){s.file.clear();return fail(error,"music: not an Ogg Vorbis stream");}
    const stb_vorbis_info info=stb_vorbis_get_info(s.vb);
    if(info.channels<1||info.channels>2||info.sample_rate<8000||info.sample_rate>192000){
        stb_vorbis_close(s.vb);s.vb=nullptr;s.file.clear();return fail(error,"music: unsupported Vorbis layout");
    }
    {
        const stb_vorbis_comment c=stb_vorbis_get_comment(s.vb);
        std::uint64_t lstart=0,lend=0,llen=0;bool hs=false,he=false,hl=false;
        for(int i=0;i<c.comment_list_length;++i)scan_loop_comment(c.comment_list[i],lstart,lend,llen,hs,he,hl);
        if(hs&&!he&&hl&&llen>0u)lend=lstart+llen;
        const std::uint64_t total=std::uint64_t(stb_vorbis_stream_length_in_samples(s.vb));
        s.set_loop_points(hs,lstart,he||(hl&&llen>0u)?lend:0u,total);
    }
    s.open=true;s.loop=loop;s.rate=std::uint32_t(info.sample_rate);s.channels=std::uint32_t(info.channels);
    stats.rate=s.rate;stats.channels=s.channels;++stats.opens;
    return true;
#elif defined(OR2_HAVE_VORBIS)
    s.file=std::move(file);s.read_at=0;
    const ov_callbacks cb{&Impl::read,&Impl::seek,nullptr,&Impl::tell};
    if(ov_open_callbacks(&s,&s.vf,nullptr,0,cb)!=0){s.file.clear();return fail(error,"music: not an Ogg Vorbis stream");}
    const vorbis_info* info=ov_info(&s.vf,-1);
    if(!info||info->channels<1||info->channels>2||info->rate<8000||info->rate>192000){ov_clear(&s.vf);s.file.clear();return fail(error,"music: unsupported Vorbis layout");}
    if(const vorbis_comment* c=ov_comment(&s.vf,-1)){
        std::uint64_t lstart=0,lend=0,llen=0;bool hs=false,he=false,hl=false;
        for(int i=0;i<c->comments;++i)scan_loop_comment(c->user_comments[i],lstart,lend,llen,hs,he,hl);
        if(hs&&!he&&hl&&llen>0u)lend=lstart+llen;
        const ogg_int64_t total_i=ov_pcm_total(&s.vf,-1);
        const std::uint64_t total=total_i>0?std::uint64_t(total_i):0u;
        s.set_loop_points(hs,lstart,he||(hl&&llen>0u)?lend:0u,total);
    }
    s.open=true;s.loop=loop;s.rate=std::uint32_t(info->rate);s.channels=std::uint32_t(info->channels);
    stats.rate=s.rate;stats.channels=s.channels;++stats.opens;
    return true;
#else
    (void)file;(void)loop;
    return fail(error,"music: no Vorbis decoder in this build");
#endif
}
bool MusicStream::prime(std::string& error){return !impl_->open||impl_->ended||!impl_->pending.empty()||refill(error);}
void MusicStream::swap(MusicStream& other) noexcept{impl_.swap(other.impl_);std::swap(stats,other.stats);}
void MusicStream::stop(){if(impl_->open)++stats.stops;impl_->close();}
bool MusicStream::playing()const{return impl_->open&&!impl_->ended;}
bool MusicStream::refill(std::string& error){
    OR2_PERF_ZONE("music stream decode");
    if(impl_->wav){   // Port: music_wav, 2048 frames at a time
        auto& s=*impl_;
        const std::size_t frame_bytes=s.wav_info.channels*(s.wav_info.bits/8u);
        if(s.wav_at>=s.wav_info.size){
            if(!s.loop){s.ended=true;++stats.ends;return true;}
            s.wav_at=s.has_loop_start?std::size_t(s.loop_start)*frame_bytes:0u;
            s.decoded_frames=s.has_loop_start?s.loop_start:0u;++stats.loops;
        }
        const std::size_t before=s.pending.size();
        s.wav_at=enhancements::music_wav_decode(s.file,s.wav_info,s.wav_at,2048,s.pending);
        if(s.trim_at_loop_end(before,(s.pending.size()-before)/2u)){
            s.wav_at=std::size_t(s.loop_start)*frame_bytes;
            s.decoded_frames=s.loop_start;++stats.loops;
        }
        return true;
    }
    if(impl_->flac){   // Port: music_wav, one FLAC frame at a time
        auto& s=*impl_;
        for(int attempt=0;attempt<2;++attempt){
            if(s.flac_at>=s.flac_info.size){
                if(!s.loop){s.ended=true;++stats.ends;return true;}
                if(s.has_loop_start){if(!s.seek_flac_loop())return fail(error,"music: FLAC loop seek failed");}
                else{s.flac_at=s.flac_info.first;s.decoded_frames=0;}
                ++stats.loops;
                if(!s.pending.empty())return true;
            }
            const std::size_t had=s.pending.size();
            s.flac_at=enhancements::music_flac_decode(s.file,s.flac_info,s.flac_at,s.pending);
            const std::size_t got=(s.pending.size()-had)/2u;
            if(got>0u){
                if(s.trim_at_loop_end(had,got)){
                    if(!s.seek_flac_loop())return fail(error,"music: FLAC loop seek failed");
                    ++stats.loops;
                }
                return true;
            }
        }
        return fail(error,"music: no FLAC frame after a loop");
    }
#if defined(OR2_ANDROID)
    auto& s=*impl_;
    if(!s.vb)return fail(error,"music: vorbis stream not open");
    short raw[4096];
    for(int attempt=0;attempt<4;++attempt){
        const int frames=stb_vorbis_get_samples_short_interleaved(s.vb,int(s.channels),raw,4096);
        if(frames>0){
            const std::size_t before=s.pending.size();
            if(s.channels==2){
                s.pending.insert(s.pending.end(),raw,raw+frames*2);
            }else{
                for(int i=0;i<frames;++i){s.pending.push_back(raw[i]);s.pending.push_back(raw[i]);}
            }
            if(s.trim_at_loop_end(before,std::size_t(frames))){
                if(stb_vorbis_seek(s.vb,unsigned(s.loop_start))==0)return fail(error,"music: loop seek failed");
                s.decoded_frames=s.loop_start;++stats.loops;
            }
            return true;
        }
        if(!s.loop){s.ended=true;++stats.ends;return true;}
        if(s.has_loop_start){
            if(stb_vorbis_seek(s.vb,unsigned(s.loop_start))==0)return fail(error,"music: loop seek failed");
            s.decoded_frames=s.loop_start;
        }else{
            if(stb_vorbis_seek_start(s.vb)==0)return fail(error,"music: loop seek failed");
            s.decoded_frames=0;
        }
        ++stats.loops;
    }
    return fail(error,"music: no data after a loop seek");
#elif defined(OR2_HAVE_VORBIS)
    auto& s=*impl_;
    char raw[8192];int section=0;
    for(int attempt=0;attempt<4;++attempt){
        const long got=ov_read(&s.vf,raw,sizeof raw,0,2,1,&section);
        if(got>0){
            const std::size_t before=s.pending.size();
            const std::size_t samples=std::size_t(got)/2u;const auto* p=reinterpret_cast<const std::int16_t*>(raw);
            if(s.channels==2)s.pending.insert(s.pending.end(),p,p+samples);
            else for(std::size_t i=0;i<samples;++i){s.pending.push_back(p[i]);s.pending.push_back(p[i]);}
            if(s.trim_at_loop_end(before,(s.pending.size()-before)/2u)){
                if(ov_pcm_seek(&s.vf,ogg_int64_t(s.loop_start))!=0)return fail(error,"music: loop seek failed");
                s.decoded_frames=s.loop_start;++stats.loops;
            }
            return true;
        }
        if(got==0){
            if(!s.loop){s.ended=true;++stats.ends;return true;}
            if(s.has_loop_start){
                if(ov_pcm_seek(&s.vf,ogg_int64_t(s.loop_start))!=0)return fail(error,"music: loop seek failed");
                s.decoded_frames=s.loop_start;
            }else{
                if(ov_raw_seek(&s.vf,0)!=0)return fail(error,"music: loop seek failed");
                s.decoded_frames=0;
            }
            ++stats.loops;continue;
        }
        if(got==OV_HOLE)continue;           // interruption in the data: skip
        return fail(error,"music: Vorbis decode error");
    }
    return fail(error,"music: no data after a loop seek");
#else
    return fail(error,"music: no Vorbis decoder in this build");
#endif
}
bool MusicStream::mix_add(double* acc,std::size_t frames,double gain,std::string& error){
    OR2_PERF_ZONE("music stream mixing");
    auto& s=*impl_;
    if(!s.open||s.ended)return true;
    const double step=double(s.rate)/48000.0;
    for(std::size_t f=0;f<frames;++f){
        const std::size_t index=std::size_t(s.position);
        // frames index and index+1 (relative to base) must be decoded
        while(!s.ended&&(index+2u-s.base)*2u>s.pending.size())if(!refill(error))return false;
        const std::size_t have=s.pending.size()/2u;
        if(index-s.base>=have)break;                                   // stream finished
        const std::size_t i0=index-s.base,i1=std::min(i0+1u,have-1u);
        const double fraction=s.position-double(index);
        const double l=s.pending[i0*2]+(s.pending[i1*2]-s.pending[i0*2])*fraction;
        const double r=s.pending[i0*2+1]+(s.pending[i1*2+1]-s.pending[i0*2+1])*fraction;
        acc[f*2]+=l*gain;acc[f*2+1]+=r*gain;
        s.position+=step;++stats.frames;
    }
    // drop the consumed source frames
    const std::size_t consumed=std::size_t(s.position)-s.base;
    if(consumed>4096u&&consumed*2u<=s.pending.size()){
        s.pending.erase(s.pending.begin(),s.pending.begin()+std::ptrdiff_t(consumed*2u));s.base+=consumed;
    }
    if(s.ended&&std::size_t(s.position)-s.base>=s.pending.size()/2u)s.close();
    return true;
}
}
